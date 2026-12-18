(ns gensymbiosis.agents.bedrock
  "One call to a model on Amazon Bedrock (the Converse API), in plain data.

  A request:
    {:model      inference profile id, e.g. \"ca.anthropic.claude-haiku-5-5\"
     :system     the system prompt (text)
     :messages   [{:role :user|:assistant :content [block ...]}]
     :tools      [{:name :description :input-schema} ...]
     :max-tokens the most it may write (always set: Bedrock reserves quota
                 for whatever this says)
     :cache?     put cache points after the system prompt and the tools}
  A block is {:text s}, {:tool-use {:id :name :input}} or
  {:tool-result {:id :content (data, sent as JSON) :error? bool}}.

  The answer: {:content [block ...] :stop-reason :end_turn|:tool_use|:max_tokens|...
               :usage {:input :output :cache-read :cache-write}}.

  Credentials come from the usual AWS chain: the task role on ECS, your
  profile or environment locally."
  (:require [clojure.string :as str])
  (:import [java.time Duration]
           [software.amazon.awssdk.core SdkNumber]
           [software.amazon.awssdk.core.client.config ClientOverrideConfiguration]
           [software.amazon.awssdk.core.document Document]
           [software.amazon.awssdk.http.urlconnection UrlConnectionHttpClient]
           [software.amazon.awssdk.regions Region]
           [software.amazon.awssdk.services.bedrockruntime BedrockRuntimeClient]
           [software.amazon.awssdk.services.bedrockruntime.model
            CachePointBlock CachePointType ContentBlock ConversationRole ConverseRequest ConverseResponse
            InferenceConfiguration Message SystemContentBlock Tool ToolConfiguration ToolInputSchema
            ToolResultBlock ToolResultContentBlock ToolResultStatus ToolSpecification ToolUseBlock]))

;; ---------------------------------------------------------------------------
;; Documents (the SDK's JSON) to and from Clojure data

(defn ->doc
  "Clojure data as a Document: maps (keyword or string keys), sequences,
  strings, numbers, booleans, nil."
  ^Document [x]
  (cond
    (nil? x)        (Document/fromNull)
    (map? x)        (Document/fromMap (into {} (map (fn [[k v]] [(if (keyword? k) (name k) (str k)) (->doc v)])) x))
    (string? x)     (Document/fromString x)
    (keyword? x)    (Document/fromString (name x))
    (boolean? x)    (Document/fromBoolean x)
    (integer? x)    (Document/fromNumber (long x))
    (number? x)     (Document/fromNumber (double x))
    (sequential? x) (Document/fromList (mapv ->doc x))
    (set? x)        (Document/fromList (mapv ->doc x))
    :else           (Document/fromString (str x))))

(defn doc->
  "A Document as Clojure data, with keyword keys."
  [^Document d]
  (cond
    (nil? d)        nil
    (.isNull d)     nil
    (.isMap d)      (into {} (map (fn [[k v]] [(keyword k) (doc-> v)])) (.asMap d))
    (.isList d)     (mapv doc-> (.asList d))
    (.isString d)   (.asString d)
    (.isBoolean d)  (.asBoolean d)
    (.isNumber d)   (let [^SdkNumber n (.asNumber d)
                          s (str n)]
                      (if (re-matches #"-?\d+" s) (.longValue n) (.doubleValue n)))
    :else           nil))

;; ---------------------------------------------------------------------------
;; Requests

(defn- cache-point ^CachePointBlock []
  (-> (CachePointBlock/builder) (.type CachePointType/DEFAULT) (.build)))

(defn- result-content [content]
  (if (string? content)
    (ToolResultContentBlock/fromText content)
    (ToolResultContentBlock/fromJson (->doc (if (map? content) content {:result content})))))

(defn- block ^ContentBlock [{:keys [text tool-use tool-result]}]
  (cond
    text        (ContentBlock/fromText text)
    tool-use    (ContentBlock/fromToolUse
                 (-> (ToolUseBlock/builder)
                     (.toolUseId (:id tool-use)) (.name (:name tool-use)) (.input (->doc (or (:input tool-use) {})))
                     (.build)))
    tool-result (ContentBlock/fromToolResult
                 (cond-> (-> (ToolResultBlock/builder)
                             (.toolUseId (:id tool-result))
                             (.content [(result-content (:content tool-result))]))
                   (:error? tool-result) (.status ToolResultStatus/ERROR)
                   true (.build)))
    :else       (throw (ex-info "a block is {:text}, {:tool-use} or {:tool-result}" {}))))

(defn- message ^Message [{:keys [role content]}]
  (-> (Message/builder)
      (.role (if (= :assistant (keyword role)) ConversationRole/ASSISTANT ConversationRole/USER))
      (.content ^java.util.Collection (mapv block content))
      (.build)))

(defn- tool ^Tool [{:keys [name description input-schema]}]
  (Tool/fromToolSpec
   (-> (ToolSpecification/builder)
       (.name name) (.description description)
       (.inputSchema (ToolInputSchema/fromJson (->doc (or input-schema {:type "object" :properties {}}))))
       (.build))))

(defn request
  "The SDK's ConverseRequest for a request in data."
  ^ConverseRequest [{:keys [model system messages tools max-tokens cache?]}]
  (cond-> (ConverseRequest/builder)
    true          (.modelId model)
    system        (.system ^java.util.Collection
                   (cond-> [(SystemContentBlock/fromText system)]
                     cache? (conj (SystemContentBlock/fromCachePoint (cache-point)))))
    true          (.messages ^java.util.Collection (mapv message messages))
    (seq tools)   (.toolConfig (-> (ToolConfiguration/builder)
                                   (.tools ^java.util.Collection
                                    (cond-> (mapv tool tools)
                                      cache? (conj (Tool/fromCachePoint (cache-point)))))
                                   (.build)))
    true          (.inferenceConfig (-> (InferenceConfiguration/builder) (.maxTokens (int (or max-tokens 1024))) (.build)))
    true          (.build)))

;; ---------------------------------------------------------------------------
;; Answers

(defn- block-> [^ContentBlock b]
  (cond
    (.text b)    {:text (.text b)}
    (.toolUse b) (let [u (.toolUse b)] {:tool-use {:id (.toolUseId u) :name (.name u) :input (or (doc-> (.input u)) {})}})
    :else        nil))

(defn- n [x] (if x (long x) 0))

(defn answer
  "A ConverseResponse as data."
  [^ConverseResponse r]
  (let [u (.usage r)]
    {:content     (vec (keep block-> (some-> r .output .message .content)))
     :stop-reason (keyword (str/lower-case (str (.stopReasonAsString r))))
     :usage       {:input       (n (some-> u .inputTokens))
                   :output      (n (some-> u .outputTokens))
                   :cache-read  (n (some-> u .cacheReadInputTokens))
                   :cache-write (n (some-> u .cacheWriteInputTokens))}}))

;; ---------------------------------------------------------------------------
;; The client

(defn client
  "A Bedrock runtime client for `region`, with a generous timeout (a
  model can take a while to think)."
  ^BedrockRuntimeClient [region]
  (-> (BedrockRuntimeClient/builder)
      (.region (Region/of region))
      (.httpClientBuilder (-> (UrlConnectionHttpClient/builder)
                              (.connectionTimeout (Duration/ofSeconds 10))
                              (.socketTimeout (Duration/ofSeconds 120))))
      (.overrideConfiguration ^ClientOverrideConfiguration
       (-> (ClientOverrideConfiguration/builder) (.apiCallTimeout (Duration/ofSeconds 150)) (.build)))
      (.build)))

(defn converse-fn
  "A function of a request (data) to an answer (data), calling Bedrock in
  `region` with one client made on first use."
  [region]
  (let [c (delay (client region))]
    (fn [req] (answer (.converse ^BedrockRuntimeClient @c (request req))))))
