(ns build
  (:require [clojure.tools.build.api :as b]))

(def lib 'io.github.dfornika/gensymbiosis)
(def version "0.2.0-SNAPSHOT")
(def class-dir "target/classes")
(def uber-file "target/gensymbiosis.jar")

;; Delay so that `clojure -T:build clean` doesn't have to resolve the full basis.
(def basis (delay (b/create-basis {:project "deps.edn"})))

(defn clean [_]
  (println "Cleaning target...")
  (b/delete {:path "target"}))

(defn uber [_]
  (clean nil)
  (println (str "Copying sources to " class-dir "..."))
  ;; The browser's .cljs sources aren't needed in the jar: its built JS is
  ;; already under resources/public/ui/js.
  (b/copy-dir {:src-dirs ["src/main" "resources"]
               :target-dir class-dir
               :ignores [".*~$" "^#.*#$" "^\\.#.*" "^.DS_Store$" ".*\\.cljs$"]})
  (println (str "Compiling " lib " " version "..."))
  (b/compile-clj {:basis @basis
                  :src-dirs ["src/main"]
                  :class-dir class-dir
                  :ns-compile ['gensymbiosis.main]})
  (println (str "Building uberjar: " uber-file "..."))
  (b/uber {:class-dir class-dir
           :uber-file uber-file
           :basis @basis
           :main 'gensymbiosis.main}))
