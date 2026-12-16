(ns gensymbiosis.life.schema
  "What a viable gene, genome and organism are, in malli.

  A genome is bytes (gensymbiosis.life.dna). Genomes from before bytes, a
  vector of genes (gensymbiosis.life.genes forms), are still accepted:
  the world translates them back into bytes. Neither the ribosome nor the
  gene code needs these to stay safe (anything they don't understand does
  nothing), but the world checks every organism that arrives from outside
  (a browser, the playground, an agent) against them, and `explain-gene`
  says what's wrong with a gene in plain words."
  (:require [malli.core :as m]
            [malli.error :as me]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.genes :as genes]))

(def registry
  (merge
   (m/default-schemas)
   {::arg      [:int {:min (- genes/max-arg) :max genes/max-arg}]
    ::divisor  [:int {:min 1 :max genes/max-arg}]
    ::bound    [:int {:min (- genes/limit) :max genes/limit}]
    ::num-fn   [:or
                [:enum 'inc 'dec]
                [:and seq? [:cat [:enum '+ '- '*] ::arg]]
                [:and seq? [:cat [:enum 'mod 'quot] ::divisor]]]
    ::pred     [:or
                [:enum 'even? 'odd? 'pos? 'neg? 'zero?]
                [:and seq? [:cat [:enum '< '> '=] ::bound]]]
    ::token    (into [:enum] (sort genes/tokens))
    ::gene     [:and seq?
                [:orn
                 [:map    [:cat [:= 'map] ::num-fn]]
                 [:filter [:cat [:= 'filter] ::pred]]
                 [:remove [:cat [:= 'remove] ::pred]]
                 [:take   [:cat [:= 'take] [:int {:min 0 :max 16}]]]
                 [:drop   [:cat [:= 'drop] [:int {:min 0 :max 16}]]]
                 [:dedupe [:cat [:= 'dedupe]]]
                 [:repeat [:cat [:= 'repeat] [:int {:min 1 :max 3}]]]
                 [:sum    [:cat [:= 'sum] [:int {:min 2 :max 4}]]]
                 [:tag    [:cat [:= 'tag] ::pred ::token]]]]
    ::genes    [:vector {:min 1 :max genes/max-genes} ::gene]
    ::bytes    [:vector {:min 1 :max dna/max-bytes} [:int {:min 0 :max 255}]]
    ::genome   [:or ::bytes ::genes]
    ::id       [:re #"^[hv][0-9]+$"]
    ::organism [:map
                [:id ::id]
                [:kind [:enum :host :virus]]
                [:name {:optional true} [:string {:min 1 :max 40}]]
                [:genome ::genome]
                [:parent {:optional true} [:maybe ::id]]
                [:hue {:optional true} number?]
                [:energy {:optional true} number?]
                [:state {:optional true} [:enum :S :I :R]]
                [:infection {:optional true}
                 [:maybe [:map [:virus [:maybe ::id]] [:genes [:vector any?]]]]]]}))

(def options {:registry registry})

(def Gene (m/schema ::gene options))
(def Genome (m/schema ::genome options))
(def Genes (m/schema ::genes options))
(def Organism (m/schema ::organism options))

(def gene? (m/validator Gene))
(def genome? (m/validator Genome))
(def genes? (m/validator Genes))
(def organism? (m/validator Organism))

(defn explain-gene
  "nil for a viable gene, otherwise why not, in words."
  [gene]
  (when-not (gene? gene)
    (str "not a viable gene: " (pr-str gene)
         (when-not (and (seq? gene) (contains? genes/gene-ops (first gene)))
           (str "; genes start with one of " (pr-str (sort (map str genes/gene-ops))))))))

(defn explain
  "nil for a viable organism, otherwise a short account of what's wrong."
  [organism]
  (when-not (organism? organism)
    (if-let [bad (and (map? organism) (sequential? (:genome organism))
                      (not (every? int? (:genome organism)))
                      (first (keep explain-gene (:genome organism))))]
      bad
      (pr-str (me/humanize (m/explain Organism organism))))))
