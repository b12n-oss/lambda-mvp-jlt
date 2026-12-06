(ns build-info-test
  (:require [clojure.test :refer [deftest is run-tests]]))

(load-file "script/build_info.clj")

(deftest web-variant-is-read-from-build-info
  (is (script.build-info/web? {:variant "web"}))
  (is (not (script.build-info/web? {:variant "runtime"})))
  (is (not (script.build-info/web? nil))))

(deftest default-function-name-keeps-variants-apart
  (is (= "lambda-mvp-jlt" (script.build-info/default-function-name nil)))
  (is (= "lambda-mvp-jlt" (script.build-info/default-function-name {:variant "runtime"})))
  (is (= "lambda-mvp-jlt-web" (script.build-info/default-function-name {:variant "web"}))))

(deftest adapter-layer-arn-follows-region-and-arch
  (is (= "arn:aws:lambda:ap-southeast-2:753240598075:layer:LambdaAdapterLayerArm64:30"
         (script.build-info/adapter-layer-arn "ap-southeast-2" "arm64")))
  (is (= "arn:aws:lambda:us-east-1:753240598075:layer:LambdaAdapterLayerX86:30"
         (script.build-info/adapter-layer-arn "us-east-1" "x86_64"))))

(deftest with-nonce-merges-into-existing-variables
  (is (= {"Variables" {"BENCH_NONCE" "7"}}
         (script.build-info/with-nonce nil "7")))
  (is (= {"Variables" {"AWS_LWA_PORT" "9000" "BENCH_NONCE" "7"}}
         (script.build-info/with-nonce {"AWS_LWA_PORT" "9000" "BENCH_NONCE" "1"} "7"))))

(let [{:keys [fail error]} (run-tests 'build-info-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
