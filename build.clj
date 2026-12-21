;; SPDX-FileCopyrightText: 2026 Clark Communications Corporation
;; SPDX-License-Identifier: EPL-1.0

(ns build
  "Build and publish com.dcj/inet.data to Clojars.

  THIS LIBRARY IS PART JAVA. `src/ragel` holds two Ragel grammars that generate
  Java parsers, `src/java` holds seven hand-written Java classes, and
  `src/clojure` holds the Clojure that imports them. So the jar carries
  compiled classes as well as source, and `ci` has two steps a pure-Clojure
  build does not: `ragel` and `javac`.

  REPLACES a Leiningen project.clj using lein-ragel 0.1.0, whose only
  publishing target was a private repository that no consumer could resolve
  without credentials. The artifact there never left 0.5.9-SNAPSHOT."
  (:refer-clojure :exclude [test])
  (:require [build-provenance.write :as bp]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.tools.build.api :as b]
            [codox.md.build :as doc]
            [deps-deploy.deps-deploy :as dd])
  (:import [java.util.zip ZipFile]))

(def lib 'com.dcj/inet.data)
(def version "0.5.9")
(def ^:private class-dir "target/classes")
(def ^:private ragel-dir "target/ragel")
(def ^:private description "Represent and manipulate various Internet entities as data")
(def ^:private url "https://github.com/dcj/inet.data")

(def ^:private jar-file (format "target/%s-%s.jar" (name lib) version))
(def ^:private license-entry "META-INF/LICENSE")
(def ^:private changelog-entry
  (format "docs/%s/%s/guides/CHANGELOG.md" (namespace lib) (name lib)))
(def ^:private provenance-entry
  (format "META-INF/%s/%s/build-provenance.edn" (namespace lib) (name lib)))

;; Every class the jar must carry. Named rather than counted, and checked
;; against the jar itself: a javac or ragel step that silently did nothing
;; would otherwise pass every build-time assertion and ship a jar whose
;; Clojure cannot import what it needs.
(def ^:private required-classes
  ["inet/data/InetDataException.class"
   "inet/data/ip/IPParser.class"
   "inet/data/ip/IPException.class"
   "inet/data/ip/IPAddressException.class"
   "inet/data/ip/IPNetworkException.class"
   "inet/data/ip/IPNetworkComparison.class"
   "inet/data/dns/DNSDomainParser.class"
   "inet/data/dns/DNSDomainException.class"
   "inet/data/dns/DNSDomainComparison.class"])

(defn- sh! [& args]
  (let [{:keys [exit out err]} (apply shell/sh args)]
    (when-not (zero? exit)
      (throw (ex-info (str (str/join " " args) " failed: " (str/trim (str err out)))
                      {:args args :exit exit})))
    (str/trim (or out ""))))

(defn- git [& args] (apply sh! "git" args))

(defn- refuse [msg data]
  (throw (ex-info (str "REFUSING TO DEPLOY: " msg) data)))

(defn- snapshot? [] (str/ends-with? version "-SNAPSHOT"))

(defn ragel
  "Generate the Java parsers from the Ragel grammars in src/ragel.

  `-J` selects Java as the host language. Ragel is not a Maven artifact, so it
  has to be on PATH; the failure is reported here rather than as a javac error
  about a missing class."
  [opts]
  (when-not (try (sh! "ragel" "--version") true (catch Exception _ false))
    (throw (ex-info "ragel is not on PATH. `brew install ragel`." {})))
  (doseq [rl (->> (file-seq (io/file "src/ragel"))
                  (filter #(str/ends-with? (.getName %) ".java.rl")))]
    (let [rel (-> (.getPath rl)
                  (str/replace-first "src/ragel/" "")
                  (str/replace #"\.rl$" ""))
          out (io/file ragel-dir rel)]
      (io/make-parents out)
      (sh! "ragel" "-J" "-o" (.getPath out) (.getPath rl))
      (println "  ragel ->" (.getPath out))))
  opts)

(defn javac
  "Compile src/java and the generated parsers into target/classes."
  [opts]
  (b/javac {:src-dirs ["src/java" ragel-dir]
            :class-dir class-dir
            :basis (b/create-basis {})
            :javac-opts ["--release" "11" "-Xlint:-options"]})
  opts)

(defn test "Run all the tests." [opts]
  (let [{:keys [exit]} (b/process {:command-args ["clojure" "-M:test"]})]
    (when-not (zero? exit) (throw (ex-info "tests failed" {:exit exit}))))
  opts)

(defn- jar-opts [opts]
  (assoc opts
         :lib lib :version version
         :jar-file jar-file
         :description description
         :url url
         :pom-data [[:description description]
                    [:url url]
                    [:licenses
                     [:license
                      [:name "Eclipse Public License 1.0"]
                      [:url "https://www.eclipse.org/legal/epl-v10.html"]]]]
         :scm {:tag (str "v" version) :url url}
         :basis (b/create-basis {})
         :class-dir class-dir
         :target "target"
         :src-dirs ["src/clojure"]))

(defn- check-jar-entry! [entry]
  (with-open [z (ZipFile. (io/file jar-file))]
    (when-not (.getEntry z entry)
      (throw (ex-info (str jar-file " lacks " entry) {:entry entry})))))

(defn- check-jar-classes!
  "Every Java class the Clojure imports is in the jar."
  []
  (with-open [z (ZipFile. (io/file jar-file))]
    (let [missing (remove #(.getEntry z %) required-classes)]
      (when (seq missing)
        (throw (ex-info (str jar-file " lacks compiled class(es): " (pr-str (vec missing))
                             ". Delete target/ and run `ci`.")
                        {:missing (vec missing)}))))))

(defn- jar-provenance []
  (let [f (io/file jar-file)]
    (when (.isFile f)
      (try
        (with-open [z (ZipFile. f)]
          (when-let [e (.getEntry z provenance-entry)]
            (with-open [in (.getInputStream z e)] (edn/read-string (slurp in)))))
        (catch Exception _ nil)))))

(defn- check-docs!
  "Every namespace under src/clojure produced a Markdown page.

  codox LOADS each namespace it documents and REPORTS a failure to load
  without failing, so a missing class produced a jar that documented one
  namespace out of seven and still built."
  []
  (let [nss (->> (file-seq (io/file "src/clojure"))
                 (filter #(str/ends-with? (.getName %) ".clj"))
                 (map #(-> (.getPath %)
                           (str/replace-first "src/clojure/" "")
                           (str/replace #"\.clj$" "")
                           (str/replace "/" ".")
                           (str/replace "_" "-")))
                 sort)
        docs (format "target/doc-resources/docs/%s/%s" (namespace lib) (name lib))
        missing (remove #(.isFile (io/file docs (str % ".md"))) nss)]
    (when (seq missing)
      (throw (ex-info (str "codox documented " (- (count nss) (count missing)) " of "
                          (count nss) " namespaces. Missing: " (pr-str (vec missing))
                          ". Each is a namespace codox could not load.")
                      {:missing (vec missing) :namespaces nss})))
    (println (str "  documented " (count nss) " namespaces"))))

(defn ci
  "Generate, compile, test, build the jar, then check the jar."
  [opts]
  (b/delete {:path "target"})
  (println "\nGenerating parsers with ragel...")
  (ragel opts)
  (println "\nCompiling Java...")
  (javac opts)
  (test opts)
  (let [opts (jar-opts opts)]
    (println "\nWriting pom.xml...")
    (b/write-pom opts)
    (println "\nGenerating API docs...")
    ;; target/classes is a source path so that codox, which LOADS each
    ;; namespace it documents, can resolve the compiled Java that
    ;; inet.data.ip and inet.data.dns import. Without it codox printed a
    ;; ClassNotFoundException per namespace, carried on, and produced a jar
    ;; documenting inet.data.util alone. check-docs! below is what makes that
    ;; a build failure rather than a quiet omission.
    (doc/generate-docs {:lib lib :version version :description description
                        :source-paths ["src/clojure" class-dir]
                        :source-uri (str url "/blob/{git-commit}/{filepath}#L{line}")})
    (check-docs!)
    (b/copy-file {:src "CHANGELOG.md" :target (str "target/doc-resources/" changelog-entry)})
    (println "\nCopying source...")
    ;; target/classes already holds the compiled Java, so this adds to it
    ;; rather than replacing it.
    (b/copy-dir {:src-dirs ["src/clojure" "resources" "target/doc-resources"]
                 :target-dir class-dir})
    (b/copy-file {:src "LICENSE" :target (str class-dir "/" license-entry)})
    (println "\nWriting build provenance...")
    (bp/write! {:lib lib :version version :class-dir class-dir})
    (println "\nBuilding JAR...")
    (b/jar opts)
    (check-jar-entry! license-entry)
    (check-jar-entry! changelog-entry)
    (check-jar-entry! "inet/data/ip.clj")
    (check-jar-classes!)
    (let [head (git "rev-parse" "HEAD")]
      (when-not (= head (:commit (jar-provenance)))
        (throw (ex-info (str jar-file " carries no build-provenance naming HEAD") {:head head}))))
    (println "built" jar-file)
    opts))

(defn- check-deployable! []
  (let [head (git "rev-parse" "HEAD")
        tag (str "v" version)
        prov (jar-provenance)]
    (when (snapshot?)
      (refuse (str "version is " version) {:version version}))
    (when (seq (git "status" "--porcelain"))
      (refuse "the working tree has uncommitted changes, so the artifact would not correspond to any commit."
              {:dirty (git "status" "--porcelain")}))
    (let [strays (->> (str/split-lines
                       (git "status" "--porcelain" "--ignored" "-uall" "src/clojure" "resources"))
                      (remove str/blank?))]
      (when (seq strays)
        (refuse (str "src/clojure or resources/ holds untracked or ignored file(s), and the jar "
                     "packs those whole: " (pr-str (vec strays)))
                {:strays (vec strays)})))
    (when (str/blank? (git "tag" "-l" tag))
      (refuse (str "there is no tag " tag ". Run `clojure -T:build tag`.") {:tag tag}))
    (when-not (= head (git "rev-parse" (str tag "^{commit}")))
      (refuse (str tag " does not point at HEAD.") {:tag tag :head head}))
    (when-not prov
      (refuse (str "no build-provenance in " jar-file ". Run `clojure -T:build ci` first.") {}))
    (when-not (= version (:version prov))
      (refuse (str "the jar was built at version " (pr-str (:version prov))
                   " but this deploy is for " version ". target/ is stale; run `ci`.") {}))
    (when-not (= head (:commit prov))
      (refuse (str "the jar was built from " (:commit-abbreviated prov) " but HEAD is "
                   (subs head 0 7) ". target/ is stale; run `ci`.") {}))
    (when (:dirty prov)
      (refuse "the jar was built from a dirty tree." {:provenance prov}))
    (when (str/blank? (System/getenv "CLOJARS_PASSWORD"))
      (refuse "CLOJARS_PASSWORD is unset." {}))
    (println (str "\nPreconditions OK: " version " @ " (:commit-abbreviated prov)))))

(defn install "Install the JAR locally." [opts]
  (b/install (jar-opts opts))
  opts)

(defn tag "Tag HEAD as v<version>." [opts]
  (when (snapshot?)
    (throw (ex-info (str "REFUSING TO TAG a snapshot: " version) {:version version})))
  (let [t (str "v" version)
        head (git "rev-parse" "HEAD")]
    (if (str/blank? (git "tag" "-l" t))
      (do (git "tag" "-a" t "-m" (str (name lib) " " version))
          (println "tagged" t "at" (subs head 0 8)))
      (if (= head (git "rev-parse" (str t "^{commit}")))
        (println t "already points at" (subs head 0 8))
        (throw (ex-info (str t " exists and points elsewhere.") {:tag t})))))
  opts)

(defn deploy "Publish target/'s jar to Clojars. :force true skips the checks." [opts]
  (let [{:keys [jar-file] :as opts} (jar-opts opts)]
    (when-not (:force opts) (check-deployable!))
    (dd/deploy {:installer :remote :sign-releases? false
                :artifact (b/resolve-path jar-file)
                :pom-file (b/pom-path {:lib lib :class-dir class-dir})})
    (println "deployed" lib version))
  opts)

(defn release "ci, then deploy." [opts]
  (-> opts ci deploy))
