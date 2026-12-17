(ns gensymbiosis.http.export-api
  "Downloads for people who'd rather do their own genomic epidemiology:
  family trees in Newick, genomes as FASTA (or JSON), and BLAST-style
  search hits with their alignments. All read-only, and open to access
  tokens (see gensymbiosis.http.auth-api/token-path?) as well as the
  signed-in page.

    GET /api/export/newick    env, kind (virus), n (50, at most 500)
    GET /api/export/genomes   env, kind, state, n (100, at most 500), format (fasta or json)
    GET /api/export/search    env, id or genome, kind, n, hits, format (json or text)

  A genome's bytes are written as hex, two characters a byte, so a FASTA
  sequence is 2 x as long as the genome. They're opcodes, not nucleotides
  or amino acids: tools that check the alphabet will want them as text."
  (:require [clojure.string :as str]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.mcp :as mcp]
            [gensymbiosis.world :as world]))

(def max-n 500)

(defn- world-for [{:keys [environments] w :world} env]
  (or (when environments (envs/world-of environments (when (seq env) env)))
      (when (or (nil? env) (= "home" env)) w)))

(defn- kind-of [k] (case (some-> k name) "host" :host "virus" :virus nil))

(defn- state-of [s] (case (some-> s name) "S" :S "I" :I "R" :R nil))

(defn- clamp [lo hi default x] (max lo (min hi (or x default))))

(defn- text
  "A plain-text download called `filename`."
  [body content-type filename]
  {:status  200
   :headers {"Content-Type" (str content-type "; charset=utf-8")
             "Content-Disposition" (str "attachment; filename=\"" filename "\"")
             "Cache-Control" "no-store"}
   :body    body})

(defn- stem [env what w]
  (str "gensymbiosis-" (or (not-empty env) "home") "-" what "-tick" (:tick (world/state w))))

(defn fasta-header
  "One organism's FASTA header: its id, then key=value pairs."
  [o]
  (str ">" (:id o)
       (apply str (for [k [:kind :state :faction :name :age :energy :parent]
                        :let [v (get o k)]
                        :when (some? v)]
                    (str " " (name k) "="
                         (cond (keyword? v) (name v)
                               (float? v)   (format "%.1f" (double v))
                               :else        (str/replace (str v) #"\s+" "_")))))))

(defn fasta
  "Organisms with byte genomes as FASTA: hex, 60 characters a line."
  [organisms]
  (str/join
   (for [o organisms
         :when (dna/byte-genome? (:genome o))
         :let [hex (str/join (map #(format "%02x" (bit-and (int %) 0xff)) (:genome o)))]]
     (str (fasta-header o) "\n"
          (str/join "\n" (map #(apply str %) (partition-all 60 hex))) "\n"))))

(defn search-text
  "Search hits as text, one block a hit, alignment included."
  [{:keys [query sampled hits]}]
  (str "# query: " (:length query) " bytes, " (:genes query) " genes; searched " sampled " organisms\n"
       (str/join
        (for [{:keys [id kind state score identity distance alignment] q :query s :subject} hits]
          (str "\n> " id " " kind " " state "  score=" score
               " identity=" (format "%.2f" (double identity)) " distance=" distance
               " query=" (str/join "-" q) " subject=" (str/join "-" s) "\n"
               alignment "\n")))))

(defn routes [{:keys [environments] w :world :as system}]
  (let [no-world {:status 404 :body {:error "no such environment"}}
        q        (fn [req] (-> req :parameters :query))
        ctx      {:world w :environments environments :public? true
                  :encode str :json-safe identity}]
    [["/api/export" {:tags #{"export"}}
      ["/newick"
       {:get {:summary "A family tree of living organisms, in Newick (env, kind: virus or host, n up to 500)"
              :parameters {:query [:map [:env {:optional true} :string] [:kind {:optional true} :string]
                                   [:n {:optional true} :int]]}
              :handler (fn [req]
                         (let [{:keys [env kind n]} (q req)
                               kind (or (kind-of kind) :virus)]
                           (if-let [w (world-for system env)]
                             (text (str (world/phylogeny (world/state w) kind (clamp 2 max-n 50 n)) "\n")
                                   "text/plain" (str (stem env (str (name kind) "-tree") w) ".nwk"))
                             no-world)))}}]
      ["/genomes"
       {:get {:summary "Genomes of living organisms (env, kind, state, n up to 500) as FASTA (hex bytes), or as JSON with format=json"
              :parameters {:query [:map [:env {:optional true} :string] [:kind {:optional true} :string]
                                   [:state {:optional true} :string] [:n {:optional true} :int]
                                   [:format {:optional true} :string]]}
              :handler (fn [req]
                         (let [{:keys [env kind state n format]} (q req)]
                           (if-let [w (world-for system env)]
                             (let [os (world/organisms w :kind (kind-of kind) :state (state-of state)
                                                       :n (clamp 1 max-n 100 n))]
                               (if (= "json" format)
                                 {:status 200
                                  :body {:tick (:tick (world/state w))
                                         :organisms (mapv (fn [o]
                                                            (cond-> (dissoc o :hue)
                                                              (dna/byte-genome? (:genome o)) (update :genome dna/hex)
                                                              (keyword? (:kind o)) (update :kind name)
                                                              (keyword? (:state o)) (update :state name)))
                                                          os)}}
                                 (text (fasta os) "text/plain" (str (stem env "genomes" w) ".fasta"))))
                             no-world)))}}]
      ["/search"
       {:get {:summary "Organisms like a genome, BLAST style, with alignments (env, id or genome, kind, n up to 400, hits up to 20; format=text for a text report)"
              :parameters {:query [:map [:env {:optional true} :string] [:id {:optional true} :string]
                                   [:genome {:optional true} :string] [:kind {:optional true} :string]
                                   [:n {:optional true} :int] [:hits {:optional true} :int]
                                   [:format {:optional true} :string]]}
              :handler (fn [req]
                         (let [{:keys [format] :as args} (q req)
                               {:keys [data error?]} (mcp/call-tool ctx "search" (dissoc args :format))]
                           (cond
                             error?             {:status (if (re-find #"no environment" (str (:error data))) 404 400)
                                                 :body data}
                             (= "text" format)  (text (search-text data) "text/plain" "gensymbiosis-search.txt")
                             :else              {:status 200 :body data})))}}]]]))
