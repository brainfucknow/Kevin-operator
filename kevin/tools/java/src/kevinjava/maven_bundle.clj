(ns kevinjava.maven-bundle
  "Install verified release artifacts into the wrapper's Maven repository."
  (:require [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayInputStream RandomAccessFile]
           [java.nio.file FileAlreadyExistsException]
           [java.security MessageDigest]
           [java.util Properties]
           [java.util.zip ZipInputStream]))

(def goal "io.github.brainfucknow:kevin-maven-modules:1.0.0:list")

(defn- sha256 [contents]
  (apply str (map #(format "%02x" (bit-and % 0xff))
                  (.digest (MessageDigest/getInstance "SHA-256") contents))))

(defn- release-bytes []
  (let [asset "kevinjava/maven-modules"
        archive (io/resource (str asset ".zip"))
        checksum (io/resource (str asset ".sha256"))]
    (when-not (and archive checksum)
      (throw (ex-info "missing Maven module goal release bundle" {})))
    (with-open [input (io/input-stream archive)]
      (let [contents (.readAllBytes input)
            expected (first (str/split (slurp checksum) #"\s+"))]
        (when-not (= expected (sha256 contents))
          (throw (ex-info "Maven module goal release bundle SHA-256 mismatch" {})))
        contents))))

(defn- artifact-path [repository path]
  ;; Create one directory at a time so a symlink cannot redirect a write.
  (let [parts (str/split path #"/" -1)]
    (when-not (every? #(and (re-matches #"[A-Za-z0-9._-]+" %)
                            (not (#{"." ".."} %))) parts)
      (throw (ex-info (str "invalid Maven module goal bundle path: " path) {})))
    (let [directory (reduce (fn [parent name]
                              (let [child (fs/path parent name)]
                                (when (fs/sym-link? child)
                                  (throw (ex-info (str "symbolic link in Maven cache: " child) {})))
                                (fs/create-dirs child)))
                            repository (butlast parts))]
      (fs/path directory (last parts)))))

(defn- publish! [target contents]
  (when-not (fs/exists? target)
    (let [staged (fs/create-temp-file {:dir (fs/parent target) :prefix ".kevin-maven-"})]
      (try
        (with-open [output (io/output-stream (fs/file staged))]
          (.write output contents))
        ;; A hard link publishes complete bytes atomically without replacing
        ;; an artifact another invocation has just published.
        (try (fs/create-link target staged)
             (catch FileAlreadyExistsException _ nil))
        (finally
          (fs/delete-if-exists staged)))))
  (when-not (and (not (fs/sym-link? target))
                 (fs/regular-file? target)
                 (with-open [input (io/input-stream (fs/file target))]
                   (MessageDigest/isEqual contents (.readAllBytes input))))
    (throw (ex-info (str "Maven cache artifact differs from the release bundle: " target) {}))))

(def ^:private tracking-lock (Object.))

(defn- register-local! [artifact]
  (let [tracking (fs/path (fs/parent artifact) "_remote.repositories")
        key (str (fs/file-name artifact) ">")]
    ;; Resolver locks the tracking file itself in both supported Maven versions.
    ;; Keep its existing entries and append only the locally installed key.
    (locking tracking-lock
      (when (fs/sym-link? tracking)
        (throw (ex-info (str "symbolic link in Maven cache: " tracking) {})))
      (with-open [file (RandomAccessFile. (fs/file tracking) "rw")]
        (.lock (.getChannel file))
        (let [contents (byte-array (.length file))
              properties (Properties.)]
          (.readFully file contents)
          (.load properties (ByteArrayInputStream. contents))
          (when-not (.containsKey properties key)
            (.writeBytes file (str (when (pos? (alength contents)) "\n") key "=\n"))))))))

(defn seed! [repository]
  (with-open [bundle (ZipInputStream. (ByteArrayInputStream. (release-bytes)))]
    (let [repository (fs/create-dirs repository)
          prefix "repository/"]
      (loop []
        (when-let [entry (.getNextEntry bundle)]
          (let [name (.getName entry)]
            (when (str/starts-with? name prefix)
              (let [artifact (artifact-path repository (subs name (count prefix)))]
                (publish! artifact (.readAllBytes bundle))
                (register-local! artifact))))
          (recur))))))
