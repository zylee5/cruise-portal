# Demo server only. Forwarding headers for nginx/demo/passenger.conf and staff.conf (F-10 contract, Decision 4; SEC-10).
# nginx forwards the other request headers without change, for example Cookie, Content-Type, Accept, and X-CSRF-TOKEN (rule 3).
# An empty value deletes the header. Each forwarding header that a browser can send is replaced or deleted (rule 4).
proxy_set_header Host $host;
proxy_set_header X-Forwarded-Host $host;
proxy_set_header X-Forwarded-Proto https;
proxy_set_header X-Forwarded-Port 443;
proxy_set_header X-Forwarded-For $client_address;
proxy_set_header X-Forwarded-Prefix "";
proxy_set_header X-Forwarded-Ssl "";
proxy_set_header X-Forwarded-Server "";
proxy_set_header X-Real-IP "";
proxy_set_header Forwarded "";
