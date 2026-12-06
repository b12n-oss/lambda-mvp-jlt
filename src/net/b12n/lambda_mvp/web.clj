(ns net.b12n.lambda-mvp.web
  "The same demo handler served over HTTP by plumeria, for the Lambda Web
  Adapter variant (`LAMBDA_VARIANT=web jolt image`). Here `bootstrap` never
  talks to the Runtime API. The adapter layer's extension
  (/opt/extensions/lambda-adapter) polls it, and hands every event to this
  server: an HTTP trigger as the request it describes, anything else (such as
  `aws lambda invoke --payload '{}'`) as a POST of the raw event to
  /events, the adapter's default AWS_LWA_PASS_THROUGH_PATH. The adapter waits
  for GET / to answer before it takes the first event, so that path answers
  too. See docs/guide/web-adapter.md."
  (:require [net.b12n.lambda-mvp.handler :as handler]
            [plumeria.core :as http]))

(defn- request-id
  "The Lambda request id out of the adapter's x-amzn-lambda-context header,
  a JSON object carrying \"request_id\". nil when the header is absent."
  [req]
  (when-let [ctx (get-in req [:headers "x-amzn-lambda-context"])]
    (second (re-find (re-pattern "\"request_id\"\\s*:\\s*\"([^\"]+)\"") ctx))))

(defn ring-handler
  "POST /events runs the demo handler on the raw event. Every other request
  is the adapter's readiness check, or a stray, and gets a plain ok."
  [req]
  (if (and (= :post (:request-method req)) (= "/events" (:uri req)))
    {:status 200
     :headers {"Content-Type" "application/json"}
     :body (handler/handle (slurp (:body req)) {:request-id (request-id req)})}
    {:status 200
     :headers {"Content-Type" "text/plain"}
     :body "ok"}))

(defn -main [& _args]
  ;; AWS_LWA_PORT, then PORT, then 8080: the order the adapter itself reads.
  (let [port (parse-long (or (System/getenv "AWS_LWA_PORT")
                             (System/getenv "PORT")
                             "8080"))
        server (http/run-server ring-handler {:port port :host "127.0.0.1"})]
    (println "web: plumeria listening on" (str (:host server) ":" (:port server)))
    ;; run-server answers at once and serves on fibers; park the main thread.
    @(promise)))
