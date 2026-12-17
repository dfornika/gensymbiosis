(ns gensymbiosis.life.thoughts
  "What a robot is thinking, for its profile card: a line in its own
  voice, picked from what's true of it now (hungry, infected, old, wary)
  and filled in from a small grammar, Tracery-style: `#word#` in a line
  is swapped for one of that word's choices.

  Picks are seeded by the robot and a turn number, so a robot says the
  same thing on every screen and moves on to the next thought as the
  turn goes up. No language model: every line is written here.")

(def ^:private grammar
  {:food   ["a crumb" "something to eat" "a snack" "food"]
   :soon   ["soon" "any time now" "before long"]
   :place  ["the hub" "the galley" "the lab" "the airlock" "the corner"]
   :inside ["my wiring" "my code" "my head" "my genes"]
   :feel   ["odd" "fuzzy" "not quite myself" "a bit off"]})

(def ^:private rules
  "[pred lines], tried in order; every line whose pred holds is a
  candidate."
  [[#(false? (:alive %))            ["..."]]
   [#(:infection %)                 ["Something in #inside# is copying itself."
                                     "I feel #feel#. Is that a virus?"
                                     "There's a stranger's code in #inside#."]]
   [#(:provirus %)                  ["An old virus sleeps in my genes. Let it sleep."
                                     "I carry a little of someone else."]]
   [#(< (or (:energy %) 12) 4)      ["I'd trade anything for #food#."
                                     "Running low. Is there #food# near #place#?"
                                     "Hungry. So hungry."]]
   [#(> (or (:energy %) 12) 20)     ["Full up. I could copy myself #soon#."
                                     "That was a good meal."]]
   [#(= :R (keyword (:state %)))    ["I beat that infection. I'll know it next time."
                                     "Still a bit wobbly, but better."]]
   [#(:dreamt %)                    ["I dreamt a new word."
                                     "Last cycle I dreamt something I can't quite say."]]
   [#(seq (:solved %))              ["I worked something out once. I'm proud of that."]]
   [#(< (or (:age %) 0) 30)         ["Everything is new."
                                     "Where am I? What's #place#?"]]
   [#(> (or (:age %) 0) 600)        ["I've been around a while."
                                     "I remember when #place# was quieter."]]
   [#(nil? (:parent %))             ["I don't know where I came from."]]
   [#(:parent %)                    ["I wonder how my parent is doing."]]])

(def ^:private trait-lines
  {"a dreamer"           ["I keep words nobody taught me."]
   "haunted"             ["I hear echoes of an old infection."]
   "wary"                ["I don't trust strangers. Or viruses."]
   "hard to catch"       ["Viruses slide right off me."]
   "trusting"            ["Everyone's a friend until they're a virus."]
   "a creature of habit" ["Same time, same place."]
   "restless"            ["I can't keep still."]
   "fertile"             ["I'd like a big family."]
   "a big eater"         ["Is that #food# over by #place#?"]
   "sturdy"              ["Built to last, me."]
   "plain"               ["I'm a fairly ordinary robot, and that's fine."]})

(defn- pick [xs seed]
  (nth xs (mod (hash seed) (count xs))))

(defn expand
  "Swap each `#word#` in `line` for one of that word's choices."
  [line seed]
  (let [parts (re-seq #"#(\w+)#|[^#]+" line)]
    (apply str (map-indexed (fn [i [whole word]]
                              (if word
                                (pick (get grammar (keyword word) [word]) [seed i])
                                whole))
                            parts))))

(defn candidates
  "Every line that could be true of `organism` now. `traits` are the
  words from names/traits."
  [organism traits]
  (vec (concat
        (for [[ok? lines] rules :when (ok? organism) line lines] line)
        (mapcat #(get trait-lines % []) traits))))

(defn thought
  "One line for `organism` on turn `n`, filled in."
  [organism traits n]
  (let [lines (candidates organism traits)
        id    (or (:id organism) 0)]
    (when (seq lines)
      (expand (pick lines [id n]) [id n]))))
