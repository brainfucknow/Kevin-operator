(ns kevinjs.package-test
  (:require [clojure.test :refer [deftest is testing]]
            [kevinjs.package :as pkg]))

(defn- message-of [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (ex-message e))))

(deftest manager-from-the-field
  (is (= "pnpm" (pkg/detect-manager {"packageManager" "pnpm@9.1.0"} ["pnpm-lock.yaml"])))
  (is (= "yarn" (pkg/detect-manager {"packageManager" "yarn@4.5.0+sha512.abc"} ["yarn.lock" "package-lock.json"])))
  (is (= "bun" (pkg/detect-manager {"packageManager" "bun@1.1.30"} ["bun.lockb"])))
  (is (= "unknown packageManager 'deno@2.0.0'"
         (message-of #(pkg/detect-manager {"packageManager" "deno@2.0.0"} ["package-lock.json"]))))
  (is (= "packageManager names pnpm but the lockfile is yarn.lock"
         (message-of #(pkg/detect-manager {"packageManager" "pnpm@9.1.0"} ["yarn.lock"]))))
  (is (re-find #"^no lockfile" (message-of #(pkg/detect-manager {"packageManager" "pnpm@9.1.0"} [])))))

(deftest manager-from-the-lockfile
  (is (= "npm" (pkg/detect-manager {} ["npm-shrinkwrap.json"])))
  (is (= "npm" (pkg/detect-manager {} ["package-lock.json" "npm-shrinkwrap.json"])))
  (is (= "pnpm" (pkg/detect-manager {} ["pnpm-lock.yaml"])))
  (is (= "bun" (pkg/detect-manager {} ["bun.lock"])))
  (is (re-find #"^no lockfile" (message-of #(pkg/detect-manager {} []))))
  (is (= "lockfiles for several package managers: bun.lockb, pnpm-lock.yaml"
         (message-of #(pkg/detect-manager {} ["pnpm-lock.yaml" "bun.lockb"])))))

(deftest manager-commands
  (is (= ["npx" "--no-install" "vitest"] (pkg/exec-command "npm" ["vitest"])))
  (is (= ["pnpm" "exec" "eslint"] (pkg/exec-command "pnpm" ["eslint"])))
  (is (= ["yarn" "stryker"] (pkg/exec-command "yarn" ["stryker"])))
  (is (= ["bunx" "tsc"] (pkg/exec-command "bun" ["tsc"])))
  (is (= ["yarn" "add" "--dev" "a" "b"] (pkg/add-command "yarn" ["a" "b"])))
  (is (= ["npm" "install" "--save-dev" "a"] (pkg/add-command "npm" ["a"])))
  (is (= ["node" "npx" "pnpm"] (pkg/required-commands "pnpm")))
  (is (= ["node" "npx" "bun" "bunx"] (pkg/required-commands "bun"))))

(def ^:private none-installed (constantly false))

(defn- installed [& names]
  (set names))

(def ^:private no-runner "no test runner (vitest or jest) in package.json or node_modules/.bin")

(deftest runner-choice
  (is (= "vitest" (pkg/runner {"devDependencies" {"vitest" "^3"}} none-installed)))
  (is (= "vitest" (pkg/runner {"dependencies" {"vitest" "^3"} "devDependencies" {"jest" "^30"}} none-installed)))
  (is (= "jest" (pkg/runner {"dependencies" {"jest" "^30"}} none-installed)))
  (is (nil? (pkg/runner {"devDependencies" {"mocha" "^10"}} none-installed)))
  (is (= no-runner (message-of #(pkg/require-runner {"devDependencies" {"mocha" "^10"}} none-installed)))))

(deftest unlisted-runner-choice
  (testing "with neither runner listed, node_modules/.bin decides, vitest first"
    (is (= "jest" (pkg/runner {} (installed "jest"))))
    (is (= "vitest" (pkg/runner {} (installed "jest" "vitest"))))
    (is (= "vitest" (pkg/require-runner {"devDependencies" {"mocha" "1"}} (installed "vitest")))))
  (testing "a listed runner wins over an installed one"
    (is (= "jest" (pkg/runner {"devDependencies" {"jest" "1"}} (installed "vitest"))))
    (is (= "jest" (pkg/runner {"dependencies" {"jest" "1"}} (installed "vitest")))))
  (testing "only vitest and jest count"
    (is (= no-runner (message-of #(pkg/require-runner {} (installed "mocha")))))))

(deftest stryker-runner-choice
  (testing "mutate and tools prefer jest when it is listed"
    (is (= "jest" (pkg/stryker-runner {"devDependencies" {"vitest" "1" "jest" "1"}} none-installed)))
    (is (= "vitest" (pkg/stryker-runner {"dependencies" {"vitest" "1"}} none-installed)))
    (is (nil? (pkg/stryker-runner {"devDependencies" {"mocha" "1"}} none-installed)))
    (is (= no-runner (message-of #(pkg/require-stryker-runner {} none-installed)))))
  (testing "with neither listed, node_modules/.bin decides, jest first"
    (is (= "jest" (pkg/stryker-runner {} (installed "vitest" "jest"))))
    (is (= "vitest" (pkg/require-stryker-runner {} (installed "vitest")))))
  (testing "a listed runner wins over an installed one"
    (is (= "vitest" (pkg/stryker-runner {"devDependencies" {"vitest" "1"}} (installed "jest"))))))

(deftest complexity-linter-choice
  (is (= "oxlint" (pkg/complexity-linter {"devDependencies" {"oxlint" "1"}})))
  (is (= "eslint" (pkg/complexity-linter {"devDependencies" {"eslint" "1"}})))
  (is (= "eslint" (pkg/complexity-linter {"dependencies" {"eslint" "1"}})))
  (is (= "oxlint" (pkg/complexity-linter {"dependencies" {"oxlint" "1"} "devDependencies" {"eslint" "1"}})))
  (is (= "oxlint" (pkg/complexity-linter {"devDependencies" {"vitest" "1"}}))))

(deftest tool-packages
  (testing "vitest is the default runner and oxlint the default linter"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/vitest-runner" "@vitest/coverage-v8" "fast-check"
            "oxlint" "typescript" "vitest"]
           (pkg/missing-packages {} false none-installed))))
  (testing "jest, with a tsconfig.json, keeping what is listed; eslint alone brings typescript-eslint"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/jest-runner" "@stryker-mutator/typescript-checker"
            "fast-check" "typescript-eslint"]
           (pkg/missing-packages {"devDependencies" {"jest" "1" "typescript" "1" "eslint" "1"}} true none-installed))))
  (testing "with both runners listed, the jest tools are added"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/jest-runner" "fast-check" "oxlint" "typescript"]
           (pkg/missing-packages {"devDependencies" {"vitest" "1" "jest" "1"}} false none-installed))))
  (testing "with oxlint listed, neither eslint nor typescript-eslint is added"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/vitest-runner" "@vitest/coverage-v8" "fast-check" "typescript"]
           (pkg/missing-packages {"devDependencies" {"vitest" "1" "eslint" "1" "oxlint" "1"}} false none-installed))))
  (testing "dependencies count as listed"
    (is (not-any? #{"vitest" "fast-check"}
                  (pkg/missing-packages {"dependencies" {"vitest" "1" "fast-check" "1"}} false none-installed))))
  (testing "a runner in node_modules/.bin is not added, but its Stryker plugin and coverage package are"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/vitest-runner" "@vitest/coverage-v8" "fast-check"
            "oxlint" "typescript"]
           (pkg/missing-packages {} false (installed "vitest"))))
    (is (= ["@stryker-mutator/core" "@stryker-mutator/jest-runner" "fast-check" "oxlint" "typescript"]
           (pkg/missing-packages {} false (installed "vitest" "jest")))))
  (testing "a listed runner wins over one in node_modules/.bin"
    (is (= ["@stryker-mutator/core" "@stryker-mutator/vitest-runner" "@vitest/coverage-v8" "fast-check"
            "oxlint" "typescript"]
           (pkg/missing-packages {"devDependencies" {"vitest" "1"}} false (installed "jest"))))))

(deftest a-missing-lockfile-names-the-files-the-declared-manager-uses
  (is (= "no lockfile (pnpm-lock.yaml); install the dependencies first"
         (message-of #(pkg/detect-manager {"packageManager" "pnpm@9"} []))))
  (is (= "no lockfile (npm-shrinkwrap.json, package-lock.json); install the dependencies first"
         (message-of #(pkg/detect-manager {"packageManager" "npm@10"} []))))
  (is (= "no lockfile (bun.lock, bun.lockb); install the dependencies first"
         (message-of #(pkg/detect-manager {"packageManager" "bun@1"} []))))
  (is (= "no lockfile (bun.lock, bun.lockb, npm-shrinkwrap.json, package-lock.json, pnpm-lock.yaml, yarn.lock); install the dependencies first"
         (message-of #(pkg/detect-manager {} [])))))
