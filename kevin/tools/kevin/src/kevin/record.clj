(ns kevin.record
  "Tasks as plain values: ids, record commit messages and their trailers, the
  title and request of a task, and the key: value blocks that kevin start and kevin
  show print."
  (:refer-clojure :exclude [resolve])
  (:require [clojure.string :as str]))

(def ^:private slug-limit 30)

(def ^:private bases
  "Each letter of U+00C0..U+024F and U+1E00..U+1EFF that has a canonical
  decomposition, followed by the letter its decomposition starts with: the
  rest of the decomposition is combining marks, which slug drops."
  (apply hash-map (seq (str
   "ÀAÁAÂAÃAÄAÅAÇCÈEÉEÊEËEÌIÍIÎIÏIÑNÒOÓOÔOÕOÖOÙUÚUÛU"
   "ÜUÝYàaáaâaãaäaåaçcèeéeêeëeìiíiîiïiñnòoóoôoõoöoùu"
   "úuûuüuýyÿyĀAāaĂAăaĄAąaĆCćcĈCĉcĊCċcČCčcĎDďdĒEēeĔE"
   "ĕeĖEėeĘEęeĚEěeĜGĝgĞGğgĠGġgĢGģgĤHĥhĨIĩiĪIīiĬIĭiĮI"
   "įiİIĴJĵjĶKķkĹLĺlĻLļlĽLľlŃNńnŅNņnŇNňnŌOōoŎOŏoŐOőo"
   "ŔRŕrŖRŗrŘRřrŚSśsŜSŝsŞSşsŠSšsŢTţtŤTťtŨUũuŪUūuŬUŭu"
   "ŮUůuŰUűuŲUųuŴWŵwŶYŷyŸYŹZźzŻZżzŽZžzƠOơoƯUưuǍAǎaǏI"
   "ǐiǑOǒoǓUǔuǕUǖuǗUǘuǙUǚuǛUǜuǞAǟaǠAǡaǢÆǣæǦGǧgǨKǩkǪO"
   "ǫoǬOǭoǮƷǯʒǰjǴGǵgǸNǹnǺAǻaǼÆǽæǾØǿøȀAȁaȂAȃaȄEȅeȆEȇe"
   "ȈIȉiȊIȋiȌOȍoȎOȏoȐRȑrȒRȓrȔUȕuȖUȗuȘSșsȚTțtȞHȟhȦAȧa"
   "ȨEȩeȪOȫoȬOȭoȮOȯoȰOȱoȲYȳyḀAḁaḂBḃbḄBḅbḆBḇbḈCḉcḊDḋd"
   "ḌDḍdḎDḏdḐDḑdḒDḓdḔEḕeḖEḗeḘEḙeḚEḛeḜEḝeḞFḟfḠGḡgḢHḣh"
   "ḤHḥhḦHḧhḨHḩhḪHḫhḬIḭiḮIḯiḰKḱkḲKḳkḴKḵkḶLḷlḸLḹlḺLḻl"
   "ḼLḽlḾMḿmṀMṁmṂMṃmṄNṅnṆNṇnṈNṉnṊNṋnṌOṍoṎOṏoṐOṑoṒOṓo"
   "ṔPṕpṖPṗpṘRṙrṚRṛrṜRṝrṞRṟrṠSṡsṢSṣsṤSṥsṦSṧsṨSṩsṪTṫt"
   "ṬTṭtṮTṯtṰTṱtṲUṳuṴUṵuṶUṷuṸUṹuṺUṻuṼVṽvṾVṿvẀWẁwẂWẃw"
   "ẄWẅwẆWẇwẈWẉwẊXẋxẌXẍxẎYẏyẐZẑzẒZẓzẔZẕzẖhẗtẘwẙyẛſẠA"
   "ạaẢAảaẤAấaẦAầaẨAẩaẪAẫaẬAậaẮAắaẰAằaẲAẳaẴAẵaẶAặaẸE"
   "ẹeẺEẻeẼEẽeẾEếeỀEềeỂEểeỄEễeỆEệeỈIỉiỊIịiỌOọoỎOỏoỐO"
   "ốoỒOồoỔOổoỖOỗoỘOộoỚOớoỜOờoỞOởoỠOỡoỢOợoỤUụuỦUủuỨU"
   "ứuỪUừuỬUửuỮUữuỰUựuỲYỳyỴYỵyỶYỷyỸYỹy"))))

(def ^:private folds
  (merge bases {\å "aa" \ä "ae" \æ "ae" \ö "oe" \ø "oe"}))

(defn slug
  "The title in lowercase ASCII, cut to at most 30 characters just before a -:
  å becomes aa, ä and æ ae, ö and ø oe, other accented letters lose their
  accents, and each run of other characters becomes one -."
  [title]
  (let [plain (-> (str/lower-case title)
                  (str/escape folds)
                  (str/replace #"\p{M}" "")
                  (str/replace #"[^a-z0-9]+" "-")
                  (str/replace #"^-|-$" ""))
        cut (str/last-index-of plain "-" slug-limit)]
    (cond (str/blank? plain) "task"
          (<= (count plain) slug-limit) plain
          cut (subs plain 0 cut)
          :else (subs plain 0 slug-limit))))

(defn hex-part [id]
  (last (str/split id #"-")))

(defn branch [id]
  (str "swarm/" id))

(defn new-id
  "slug-hex for the title, with the first of the hex candidates that taken
  does not hold."
  [title taken candidates]
  (str (slug title) "-" (first (remove (set taken) candidates))))

(defn resolve
  "[:ok id] for the full id, the hex part of one id, or a prefix of one id;
  [:ambiguous ids] or [:none] otherwise."
  [arg ids]
  (let [ids (sort (distinct ids))
        hex (filter #(= arg (hex-part %)) ids)
        prefixed (filter #(str/starts-with? % arg) ids)]
    (cond (some #{arg} ids) [:ok arg]
          (= 1 (count hex)) [:ok (first hex)]
          (= 1 (count prefixed)) [:ok (first prefixed)]
          (seq (concat hex prefixed)) [:ambiguous (sort (distinct (concat hex prefixed)))]
          :else [:none])))

(defn free-text
  "Arguments joined with spaces, trimmed at both ends."
  [args]
  (str/trim (str/join " " args)))

(def ^:private trailers
  [["Kevin-Task" :task] ["Kevin-Record" :record] ["Kevin-From" :from]
   ["Kevin-Stage" :stage] ["Kevin-Route" :route] ["Kevin-Gates" :gates]
   ["Kevin-Needs" :needs]
   ["Kevin-Fixes" :fixes] ["Kevin-Found-By" :found-by]
   ["Kevin-Merged-Into" :merged-into] ["Kevin-Reviewed" :reviewed]
   ["Kevin-Spec-Verdict" :spec-verdict]
   ["Kevin-Missing-Tools" :missing-tools]
   ["Kevin-Backend" :backend] ["Kevin-Dispatched" :dispatched]])

(def backends
  "The backends that kevin dispatch runs and that a record can name."
  ["claude" "codex" "copilot" "mistral"])

(defn backend
  "The backend metadata for a command environment, or nil. Arguments are
  KEVIN_DISPATCHED, KEVIN_BACKEND, CLAUDECODE and CODEX_THREAD_ID.
  Dispatch takes precedence; ambiguous session markers carry nothing."
  [dispatched backend claudecode codex-thread-id]
  (let [claude? (= "1" claudecode)
        codex? (not (str/blank? codex-thread-id))]
    (cond (not (str/blank? dispatched))
          (when (some #{backend} backends) {:backend backend :dispatched "dispatched"})

          (and claude? (not codex?))
          {:backend "claude" :dispatched "session"}

          (and codex? (not claude?))
          {:backend "codex" :dispatched "session"})))

(defn- carried-backend
  "The fields without :backend and :dispatched unless both hold a value that
  a record can carry."
  [{:keys [backend dispatched] :as fields}]
  (if (and (some #{backend} backends) (#{"dispatched" "session"} dispatched))
    fields
    (dissoc fields :backend :dispatched)))

(def ^:private old-trailers
  "The trailers that records written before a rename hold, with the trailer
  that took each one's place."
  {"SwarmForge-Verdict" "Kevin-Spec-Verdict"})

(def ^:private legacy-prefix
  "The prefix of the record trailers that the old sf command wrote before the
  rename to kevin."
  "SwarmForge-")

(def ^:private families
  "The regular expression group that matches the prefix word of a record
  trailer of either family: Kevin, or the legacy SwarmForge."
  "(Kevin|SwarmForge)")

(defn trailer-key
  "The record trailer key that key stands for: a renamed trailer as the one
  that took its place, and SwarmForge-<name> as Kevin-<name>. Any other key
  stays as it is."
  [key]
  (cond (old-trailers key) (old-trailers key)
        (str/starts-with? key legacy-prefix) (str "Kevin-" (subs key (count legacy-prefix)))
        :else key))

(defn task-trailer?
  "True when line is a Kevin-Task trailer line, or one in its legacy form."
  [line]
  (boolean (re-find (re-pattern (str "^" families "-Task:")) line)))

(defn record-key?
  "True when key names the Kevin-Record trailer, or its legacy form."
  [key]
  (= "Kevin-Record" (some-> key trailer-key)))

(defn trailer-grep
  "The extended regular expression, for git log -E --grep, that matches the
  line of the trailer Kevin-<name> or its legacy form with value, which may
  itself be a regular expression."
  [name value]
  (str "^" families "-" name ": " value))

(def ^:private old-records
  "The record types written before a rename, with the type that took each one's place."
  {"verdict" "spec-verdict"})

(def ^:private record-types
  #{"created" "question" "answer" "review" "approval" "changes-requested"
    "route" "gates" "handoff" "spec-verdict" "finished" "moved" "decision"})

(defn recognized?
  "Whether parsed, legacy-normalized trailers identify a known task record."
  [{:keys [task record]}]
  (and (not (str/blank? task)) (contains? record-types record)))

(defn rejected-refusal
  "Why value cannot be the value of a `Rejected: <finding> | <reason>` trailer,
  or nil: it must be one line, split at its last ` | ` into a finding and a
  reason that are not blank. label names the option in the refusal."
  ([value] (rejected-refusal value "--rejected"))
  ([value label]
   (let [at (str/last-index-of value " | ")]
     (cond (re-find #"[\r\n]" value) (str label " takes one line")
           (nil? at) (str label " needs '<finding> | <reason>', got '" value "'")
           (or (str/blank? (subs value 0 at)) (str/blank? (subs value (+ at 3))))
           (str label " needs a finding and a reason around its last ' | ', got '" value "'")))))

(def ^:private decision-keys
  "The Lore keys that an operator decision may carry."
  #{"Directive" "Rejected"})

(defn- lore-parts
  "The key and the trimmed value of a `<Key>: <value>` text, or nil."
  [text]
  (when-let [[_ key value] (re-matches #"(?s)([^:]*):(.*)" text)]
    [key (str/trim value)]))

(defn lore-refusal
  "Why text, trimmed, cannot be an operator decision's `<Key>: <value>` Lore
  trailer, or nil: one line, key Directive or Rejected, a value that is not
  blank, and for Rejected a value that rejected-refusal accepts."
  [text]
  (let [[key value] (lore-parts text)]
    (cond (re-find #"[\r\n]" text) "--lore takes one line"
          (not (decision-keys key))
          (str "--lore needs 'Directive: <value>' or 'Rejected: <finding> | <reason>', got '" text "'")
          (str/blank? value) (str "--lore needs a value after '" key ":', got '" text "'")
          (= "Rejected" key) (rejected-refusal value "--lore Rejected"))))

(defn lore-trailer
  "The trailer line of a `<Key>: <value>` text that lore-refusal accepts, with
  the value trimmed."
  [text]
  (let [[key value] (lore-parts text)]
    (str key ": " value)))

(defn rejected-finding
  "The :finding and :reason of a `Rejected:` value, split at its last ` | `, and
  the :kind and :severity of a finding that starts with `<KIND>, <SEVERITY>: `
  (KIND DEFECT or PREMISE, SEVERITY CRITICAL, HIGH, MEDIUM or LOW), else nil."
  [value]
  (let [at (str/last-index-of value " | ")
        finding (if at (subs value 0 at) value)
        [_ kind severity] (re-find #"^(DEFECT|PREMISE), (CRITICAL|HIGH|MEDIUM|LOW): " finding)]
    {:finding finding :reason (when at (subs value (+ at 3))) :kind kind :severity severity}))

(def ^:private detectors #{"pr-review" "ci" "operator"})

(defn link-refusal
  "Why :fixes and :found-by cannot name what a new task repairs, or nil. The
  detector must be pr-review, ci or operator and needs a target; the target
  is #<number> without a leading 0, or any other text that does not start
  with # to resolve as a task id."
  [{:keys [fixes found-by]}]
  (cond (and found-by (not (detectors found-by)))
        (str "--found-by needs pr-review, ci or operator, got '" found-by "'")
        (and found-by (nil? fixes)) "--found-by needs --fixes"
        (and fixes (or (str/blank? fixes)
                       (and (str/starts-with? fixes "#") (not (re-matches #"#[1-9][0-9]*" fixes)))))
        (str "--fixes needs a task id or '#<number>', got '" fixes "'")))

(defn pull-request?
  "True when a --fixes target names a pull request, not a task."
  [target]
  (str/starts-with? target "#"))

(defn- lore-trailers
  "The Lore-id, Rejected and decision trailer lines of a record that has a
  :lore-id: the --rejected values, then the :lore trailer lines."
  [{:keys [lore-id rejected lore]}]
  (when lore-id
    (concat [(str "Lore-id: " lore-id)] (map #(str "Rejected: " %) rejected) lore)))

(defn message
  "The commit message of a record."
  [{:keys [task record text] :as rec}]
  (str "kevin " record ": " task
       (when-not (str/blank? text) (str "\n\n" text))
       "\n\n"
       (apply str (for [line (concat (lore-trailers rec)
                                     (for [[key field] trailers :when (rec field)]
                                       (str key ": " (rec field))))]
                    (str line "\n")))))

(defn- message-text
  "The paragraphs between the subject and the trailer block."
  [message]
  (let [body (str/trim (str/replace message #"\A[^\n]*" ""))
        gap (str/last-index-of body "\n\n")]
    (when gap (str/trim (subs body 0 gap)))))

(defn utc-time
  "Epoch seconds, as text, in UTC as YYYY-MM-DDTHH:MM:SSZ; nil for nil."
  [epoch-seconds]
  (when epoch-seconds
    (str (java.time.Instant/ofEpochSecond (parse-long epoch-seconds)))))

(defn parse
  "The record in a commit, given as :sha, :parents, :message, :trailers (the
  unfolded trailer lines), :author-time (epoch seconds) and :author-name. Its
  :commit is its own sha for a created record, else its first parent: the
  role's commit it was made on. Its :time is the author time in UTC and its
  :recorded-by the author name. Its :backend and :dispatched hold the
  backend it carries, both or neither. An approval also has the values of its
  `Rejected:` trailers, in order, as :rejected. A record in an old form reads
  as one in the new form."
  [{:keys [sha parents message author-time author-name] :as commit}]
  (let [pairs (for [line (:trailers commit)
                    :let [[_ k v] (re-matches #"([^:]+): ?(.*)" line)]
                    :when k]
                [k v])
        by-key (merge (into {} (for [[k v] pairs :when (not= k (trailer-key k))] [(trailer-key k) v]))
                      (into {} pairs))
        record-type (by-key "Kevin-Record")
        fields (cond-> (carried-backend (into {} (for [[key field] trailers :when (by-key key)] [field (by-key key)])))
                 record-type (assoc :record (get old-records record-type record-type)))
        text (message-text message)]
    (cond-> (assoc fields :sha sha
                   :commit (if (= "created" (:record fields)) sha (first parents)))
      author-time (assoc :time (utc-time author-time))
      author-name (assoc :recorded-by author-name)
      (not (str/blank? text)) (assoc :text text)
      (= "approval" (:record fields)) (assoc :rejected (vec (for [[k v] pairs :when (= "Rejected" k)] v))))))

(defn same-commit?
  "True when a and b name the same commit, each a full or an abbreviated sha."
  [a b]
  (boolean (and (not (str/blank? a)) (not (str/blank? b))
                (or (str/starts-with? a b) (str/starts-with? b a)))))

(defn role-commits
  "The records, oldest first, with each :commit that names an earlier record
  replaced by that record's :commit: the role's commit under them."
  [records]
  (reduce (fn [done rec]
            (let [by-sha (into {} (map (juxt :sha :commit) done))]
              (conj done (update rec :commit #(get by-sha % %)))))
          []
          records))

(defn files-value
  "Paths as one value: - when there are none, at most 40 listed."
  [paths]
  (let [limit 40]
    (cond (empty? paths) "-"
          (> (count paths) limit) (str (str/join "," (take limit paths)) ",+" (- (count paths) limit) " more")
          :else (str/join "," paths))))

(defn milestone?
  "True for the records that name a role's commit: created, review and handoff."
  [{:keys [record]}]
  (contains? #{"created" "review" "handoff"} record))

(defn with-files
  "The records with :files on each review and handoff: (diff from to) paths
  since the commit of the previous created, review or handoff record."
  [records diff]
  (first (reduce (fn [[done previous] {:keys [record commit] :as rec}]
                   (if (milestone? rec)
                     [(conj done (cond-> rec (not= "created" record) (assoc :files (files-value (diff previous commit)))))
                      commit]
                     [(conj done rec) previous]))
                 [[] nil]
                 records)))

(def ^:private brief-kept
  "The records that a brief always keeps."
  #{"question" "answer" "changes-requested"})

(defn brief
  "The records with all but the last limit of the records that are not
  question, answer or changes-requested left out, in order, as :records, and
  the number left out as :omitted."
  [records limit]
  (let [other? #(not (brief-kept (:record %)))
        omitted (max 0 (- (count (filter other? records)) limit))
        dropped (set (take omitted (keep-indexed #(when (other? %2) %1) records)))]
    {:records (keep-indexed #(when-not (dropped %1) %2) records)
     :omitted omitted}))

(defn- gate-fields
  "The missing-tools line of a review or handoff record."
  [{:keys [record missing-tools]}]
  (when (and (#{"review" "handoff"} record) missing-tools)
    [["missing-tools" missing-tools]]))

(defn link-fields
  "The fixes and found-by key-value pairs of a record that has them."
  [{:keys [fixes found-by]}]
  (concat (when fixes [["fixes" fixes]]) (when found-by [["found-by" found-by]])))

(defn shown-gates
  "A :gates value as kevin prints it: the comma list, or none."
  [gates]
  (if (str/blank? gates) "none" gates))

(defn- body-fields [{:keys [task record text stage route gates commit files merged-into] :as rec}]
  (case record
    "created" (concat [["branch" (branch task)] ["commit" commit] ["route" route]]
                      (link-fields rec))
    "question" [["question" text]]
    "answer" [["answer" text]]
    "review" [["commit" commit] ["files" files] ["summary" text]]
    ("changes-requested" "spec-verdict") [["reason" text]]
    "route" [["route" route]]
    "gates" [["gates" (shown-gates gates)]]
    "handoff" [["to" stage] ["branch" (branch task)] ["commit" commit] ["files" files] ["summary" text]]
    "finished" [["merged-into" merged-into]]
    "moved" [["path" text]]
    []))

(defn- fields [{:keys [record from spec-verdict backend dispatched] :as rec}]
  (concat
   [["type" record] ["from" from]]
   (when spec-verdict [["spec-verdict" spec-verdict]])
   (body-fields rec)
   (gate-fields rec)
   (when backend [["backend" (str backend " " dispatched)]])))

(defn block
  "The record as key: value lines; later lines of a value are indented by two spaces."
  [rec]
  (str/join "\n" (for [[key value] (fields rec)]
                   (str key ": " (str/replace (str value) "\n" "\n  ")))))

(defn one-line
  "text with each run of whitespace, line breaks included, as one space, trimmed."
  [text]
  (str/join " " (str/split (str/trim text) #"\s+")))

(defn created-text
  "The free text of a created record: the title, a blank line, the request."
  [title request]
  (str title "\n\n" (str/trim request)))

(defn title-and-request
  "The :title and :request in the free text of a created record."
  [text]
  (let [[title request] (str/split (or text "") #"\n\n" 2)]
    {:title title :request (str/trim (or request ""))}))

(defn read-task-file
  "The :title and :request of a task file, as tasks created before kevin kept
  them in the created record have it."
  [text]
  (let [[_ title request] (re-matches #"(?s)---\n.*?\n---\n\s*# ([^\n]*)\n?(.*)" text)]
    {:title title :request (str/trim (or request ""))}))

(defn record-trailer
  "The first key that starts with Kevin- or SwarmForge-, in any letter case,
  or nil."
  [keys]
  (let [family (re-pattern (str "(?i)^" families "-"))]
    (first (filter #(re-find family %) keys))))
