(ns kipina.whatsapp-routes
  (:require [kipina.http :as http]
            [kipina.mattermost-routes :as mm-routes]
            [kipina.whatsapp :as wa]))

(defn status [_req]
  (http/json-response 200 (wa/status)))

(defn qr [_req]
  (let [res (wa/qr)]
    (http/json-response (:status res) (:body res))))

(defn list-routes [req]
  (http/json-response 200 {:routes (wa/list-routes (:owner req))}))

(defn create-route [req]
  (let [payload (or (http/parse-json-map (http/read-body-string req)) {})
        res (wa/upsert-route! (:owner req) payload)]
    (http/json-response (:status res) (:body res))))

(defn delete-route [req]
  (let [id (get-in req [:path-params :id])
        res (wa/delete-route! (:owner req) id)]
    (http/json-response (:status res) (:body res))))

(defn list-drafts [req]
  (http/json-response 200 {:drafts (wa/list-drafts (:owner req))}))

(defn send-message [req]
  (let [payload (or (http/parse-json-map (http/read-body-string req)) {})
        res (wa/send! (:owner req) payload)]
    (http/json-response (:status res) (:body res))))

(defn inbound [req]
  (let [payload (or (http/parse-json-bytes (http/read-body-bytes req)) {})
        res (wa/handle-inbound! payload)]
    (http/json-response (:status res) (:body res))))

(defn action [req]
  (let [payload (mm-routes/parse-payload req)
        res (wa/handle-action! payload)]
    (http/json-response (:status res) (:body res))))
