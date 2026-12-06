(ns script.build-info
  "What `jolt image` last built, read from dist/build-info.edn, and the
  deploy decisions that follow from it. Loaded with load-file by
  script/aws_lifecycle.clj and script/bench_run.clj, like script/bench.clj."
  (:require [clojure.edn :as edn]))

(def path "dist/build-info.edn")

(defn read-info
  "The map `jolt image` wrote next to dist/bootstrap, or nil when there is
  none (a dist/ from before build-info existed)."
  []
  (when (.exists (java.io.File. path))
    (edn/read-string (slurp path))))

(defn web?
  "True for the plumeria + Lambda Web Adapter build (LAMBDA_VARIANT=web)."
  [info]
  (= "web" (:variant info)))

(defn default-function-name
  "Each variant gets its own function unless LAMBDA_MVP_FUNCTION_NAME says
  otherwise, so deploying one never overwrites the other."
  [info]
  (if (web? info) "lambda-mvp-jlt-web" "lambda-mvp-jlt"))

(def ^:private adapter-layer-version
  ;; awslabs/aws-lambda-web-adapter's README, checked 2026-12-06.
  30)

(defn adapter-layer-arn
  "AWS's public Lambda Web Adapter layer for `region` and a Lambda
  architecture name (arm64 or x86_64)."
  [region arch]
  (str "arn:aws:lambda:" region ":753240598075:layer:LambdaAdapterLayer"
       (if (= "arm64" arch) "Arm64" "X86") ":" adapter-layer-version))

(defn with-nonce
  "The --environment value that keeps the function's variables and sets
  BENCH_NONCE to `nonce`. A new value forces a fresh execution environment."
  [variables nonce]
  {"Variables" (assoc (or variables {}) "BENCH_NONCE" (str nonce))})
