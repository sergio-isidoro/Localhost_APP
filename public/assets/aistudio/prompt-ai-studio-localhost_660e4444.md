# Prompt para o Google AI Studio (app LocalHost)

Há dois blocos: o primeiro só com o que falta à LocalHost que está na pasta `localhost/`; o
segundo é o pedido completo, para uma LocalHost sem nada da Baby Feed.

## A tua LocalHost atual: só o que falta

A pasta `localhost/` (a versão de 15/11) já tem a API de contas e sincronização e a autoridade
`/ca.crt`, mas ainda **não tem** a recuperação de palavra-passe, as **notificações** (o interruptor
*Notificações* diz "Este servidor ainda não envia notificações") nem o **certificado público**
(https sem instalar nada nos telemóveis). Cola este bloco no AI Studio:

```text
A app LocalHost já serve a web app "Baby Feed Care" com a API /api/ (BabyFeedApiHandler) e o /ca.crt.
Acrescenta o que falta, sem mudar o que já funciona (API /_api, motor Python, mDNS, ficheiros
estáticos, a autoridade local /ca.crt). Usa só Kotlin e as bibliotecas que o projeto já tem (Room, org.json,
javax.crypto, java.security, coroutines). Faz migração Room (versão atual → +1) sem apagar dados.

A) Recuperação de palavra-passe na API /api/ (mesmas regras de PBKDF2, tokens, limite de
   tentativas e formato de erros das rotas que já existem):
   - babyfeed_users ganha recoverySalt TEXT, recoveryHash TEXT, recoveryIterations INT.
   - POST /api/register passa a devolver também "recovery": código novo de 12 caracteres de
     "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" (SecureRandom) no formato XXXX-XXXX-XXXX. Guardar só o hash
     PBKDF2 (240000 iterações, salt de 16 bytes) do código normalizado (maiúsculas, só letras e
     algarismos).
   - POST /api/recover {"user","code","password"} → 200 {"ok":true,"token","user","recovery"}: se o
     código normalizado bater certo, nova palavra-passe, NOVO código (devolvido), apagar todas as
     sessões do utilizador e criar uma nova. Erros: 401 wrong_code (utilizador ou código errados;
     conta para o limite de tentativas) | 400 bad_password | 429 too_many_attempts.
   - POST /api/password {"password"} (Bearer) → 200 {"ok":true}: muda a palavra-passe e apaga as
     outras sessões do utilizador (mantém a atual). Erros: 400 bad_password | 401 no_session.
   - POST /api/recovery (Bearer) → 200 {"ok":true,"recovery":"XXXX-XXXX-XXXX"} (substitui o código).

B) Notificações no telemóvel com a Baby Feed fechada (Web Push)

Com o ecrã bloqueado o telemóvel congela a página, por isso a Baby Feed pede ao servidor que envie
os avisos ("Hora de trocar!", "Hora de mamar") à hora certa por Web Push (RFC 8030/8291/8292).
O LocalHost tem de: dar a chave pública, guardar as inscrições e os avisos de cada conta, servir o
service worker e enviar os avisos cifrados para o serviço de push do telemóvel (Google FCM, Apple,
Mozilla) quando chega a hora. Só java.security / javax.crypto / HttpsURLConnection / org.json;
nada de bibliotecas novas. Faz migração Room (versão atual → +1) sem apagar dados.

11. Novo ficheiro server/WebPushManager.kt (um só para a app, partilhado por todas as instâncias):
    - Chave VAPID: par EC P-256 (KeyPairGenerator "EC", ECGenParameterSpec("secp256r1")), criado
      UMA vez e guardado no armazenamento interno (filesDir/push/vapid.pk8 em PKCS#8 e vapid.pub em
      X.509). Chave pública "raw" = 0x04 || X (32 bytes) || Y (32 bytes), com X e Y de
      ECPublicKey.w.affineX/affineY convertidos para exatamente 32 bytes (tirar o 0x00 inicial do
      BigInteger.toByteArray ou completar com zeros à esquerda). publicKeyB64 = base64url sem "="
      dessa chave raw (87 caracteres).
    - Tabelas Room:
      babyfeed_push_subs(endpoint TEXT PK, username TEXT, p256dh TEXT, auth TEXT, added INTEGER)
      babyfeed_push_events(username TEXT, id TEXT, at INTEGER, title TEXT, body TEXT,
                           silent INTEGER, PRIMARY KEY(username, id))
12. Rotas novas no BabyFeedApiHandler (todas POST, Bearer obrigatório como /api/data; sem sessão
    válida → 401 no_session; respostas JSON como as outras rotas):
    GET  /api/ping → acrescentar "push": publicKeyB64 (ex.: {"ok":true,"accounts":true,
         "https":8443,"push":"BHqy…"}). Se o push estiver desligado, "push": "".
    POST /api/push/subscribe {"subscription":{"endpoint":"https://…","keys":{"p256dh","auth"}}}
         → 200 {"ok":true}. Validar: endpoint começa por "https://" e tem ≤ 1000 caracteres; p256dh
         decodifica (base64url) para 65 bytes; auth para ≥ 16 bytes; senão 400 bad_subscription.
         Um endpoint pertence a UMA conta: apagar esse endpoint de qualquer outro utilizador e
         gravar para este. No máximo 10 inscrições por utilizador (apagar as mais antigas).
    POST /api/push/unsubscribe {"endpoint"} → 200 {"ok":true} (apaga se for deste utilizador).
    POST /api/push/schedule {"events":[{"id","at","title","body","silent"}]} → 200 {"ok":true}
         "events" não lista → 400 bad_events. Para cada evento (no máximo 12 por pedido): id
         texto ≤ 64 (vazio → ignorar); "at" = hora em milissegundos desde 1970; se "at" não for
         número ou for ≤ 0 → APAGAR o evento (username, id); senão inserir ou substituir com
         title/body cortados a 200 caracteres e silent booleano. Manter no máximo 12 eventos por
         utilizador (os de "at" mais próximo).
13. Service worker e ícone, servidos por TODAS as instâncias com a API Baby Feed ligada, antes dos
    ficheiros estáticos (como o /ca.crt), em qualquer pasta: caminho (sem query) que acaba em
    "/sw.js" ou "/push-icon.png".
    - Se existir um ficheiro com esse nome na pasta pedida, servir o ficheiro normalmente.
    - Senão ler o index.html dessa mesma pasta (FolderSource.readRelativeText) e:
      /sw.js → o texto entre <script type="text/plain" id="sw-source"> e o </script> seguinte,
        com "Content-Type: text/javascript; charset=utf-8" e "Cache-Control: no-cache";
      /push-icon.png → os bytes base64 do atributo href="data:image/png;base64,…" do elemento com
        id="app-touch-icon", decodificados, "Content-Type: image/png".
      Se não encontrar → 404.
    - O redirecionamento http→https não se aplica a estes dois caminhos.
14. Cifra de cada mensagem (RFC 8291, "aes128gcm"), payload = JSON UTF-8
    {"title","body","tag","silent"} em que tag = parte do id antes de ":" (ex.: "swap:abc" → "swap"):
    a) uaPublic = base64url-decode(p256dh) (65 bytes); authSecret = base64url-decode(auth).
    b) Par EC P-256 efémero novo (asPrivate, asPublic); asPublicRaw = 0x04||X||Y (65 bytes).
    c) Chave pública do telemóvel: KeyFactory "EC" com ECPublicKeySpec(ECPoint(X, Y), params) em que
       X = uaPublic[1..32], Y = uaPublic[33..64] (BigInteger positivo) e params = os ECParameterSpec
       da chave efémera. shared = KeyAgreement "ECDH" (asPrivate, chave do telemóvel) → 32 bytes.
    d) HKDF-SHA256(salt, ikm, info, L): prk = HMAC-SHA256(key = salt, ikm);
       okm = HMAC-SHA256(key = prk, info || 0x01) cortado a L bytes (L ≤ 32).
    e) ikm = HKDF(authSecret, shared, "WebPush: info" || 0x00 || uaPublic || asPublicRaw, 32)
    f) salt = 16 bytes aleatórios (SecureRandom).
       cek = HKDF(salt, ikm, "Content-Encoding: aes128gcm" || 0x00, 16)
       nonce = HKDF(salt, ikm, "Content-Encoding: nonce" || 0x00, 12)
    g) cifrado = Cipher "AES/GCM/NoPadding", SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce),
       sobre payload || 0x02 (um só registo; a tag de 16 bytes fica no fim, como o Java devolve).
    h) Corpo = salt (16) || 00 00 10 00 (record size 4096, uint32 big-endian) || 0x41 (65) ||
       asPublicRaw (65) || cifrado.
15. Autorização VAPID (RFC 8292):
    - aud = esquema + "://" + host do endpoint (com ":porta" só se o endpoint tiver porta).
    - JWT: base64url('{"typ":"JWT","alg":"ES256"}') + "." + base64url('{"aud":"…","exp":<agora em
      segundos + 43200>,"sub":"mailto:babycare@example.com"}'), sem "=".
    - Assinatura: Signature "SHA256withECDSA" com a chave privada VAPID dá DER; converter para
      64 bytes R||S (cada um com exatamente 32 bytes: tirar 0x00 à esquerda ou completar com zeros)
      e base64url sem "=". O serviço da Apple e o FCM recusam a assinatura em DER.
    - Cabeçalho: "Authorization: vapid t=<jwt>.<assinatura>, k=<publicKeyB64>".
16. Envio: HttpsURLConnection POST para o endpoint (timeouts 10 s, NUNCA na thread principal) com
    "Content-Encoding: aes128gcm", "Content-Type: application/octet-stream", "TTL: 3600",
    "Urgency: high", Content-Length e o corpo do ponto 14. 201 (ou outro 2xx) = entregue;
    404 ou 410 = inscrição morta → apagar de babyfeed_push_subs; outros códigos → registar no
    TrafficMonitor/log com o código e o texto da resposta (para eu ver no dashboard porque falhou).
17. Agendador: enquanto o serviço em primeiro plano estiver ativo, de 5 em 5 segundos (corrotina em
    Dispatchers.IO), e também com um alarme AlarmManager.setExactAndAllowWhileIdle para o "at" mais
    próximo (o telemóvel do servidor pode estar em Doze; usar o PARTIAL_WAKE_LOCK que já existe
    durante o envio): ler os eventos com at ≤ agora. Os que têm agora − at > 3 600 000 ms
    (servidor esteve desligado) são só apagados. Os outros: enviar o payload a TODAS as inscrições
    desse utilizador e depois apagar o evento — exceto se nenhum envio chegou a ter resposta HTTP
    (sem rede): aí o evento fica para o ciclo seguinte (ver ponto 19).
18. Dashboard / Definições: mostrar "Notificações Baby Feed: N inscrições, M avisos agendados" e um
    botão "Enviar notificação de teste" (envia {"title":"Baby Feed Care","body":"Teste do LocalHost",
    "tag":"test","silent":false} a todas as inscrições) que mostra o código HTTP de cada envio.
19. O telemóvel do LocalHost precisa de internet (Wi-Fi com acesso à internet) para chegar ao FCM
    e à Apple; sem internet, registar o erro e tentar outra vez no ciclo seguinte enquanto
    agora − at ≤ 3 600 000 ms.

C) Certificado público, sem instalar nada nos telemóveis (DuckDNS + Let's Encrypt)

Os browsers só confiam sozinhos em certificados de autoridades públicas, e estas só os dão a nomes
de domínio públicos. Um nome grátis <nome>.duckdns.org aponta para o IP deste telemóvel na rede de
casa, e o Let's Encrypt dá-lhe um certificado validado por um registo DNS TXT (ACME DNS-01,
RFC 8555) que o DuckDNS escreve: não se abre nenhuma porta no router e nada fica acessível da
internet. Só java.security / javax.crypto / HttpsURLConnection / org.json.

20. Ecrã Certificados → secção "Certificado público (DuckDNS + Let's Encrypt)":
    - campos "Nome DuckDNS" (aceitar "babycare-silva", "babycare-silva.duckdns.org" ou com https://;
      guardar só o nome; tem de casar com ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$) e "Token DuckDNS"
      (o código do topo de duckdns.org; campo de palavra-passe, guardado só no armazenamento
      interno da app, NUNCA escrito em logs, no TrafficMonitor nem em URLs mostrados);
    - caixa "Aceito o acordo de subscritor do Let's Encrypt" com o link
      https://letsencrypt.org/repository/ (sem ela marcada não se pede certificado);
    - escolha da instância HTTPS que usa o certificado (por omissão a da porta 8443 da pasta da
      Baby Feed), botão "Pedir certificado agora", e o estado: IP publicado, validade do
      certificado, último erro.
21. DuckDNS (HTTPS GET, timeout 20 s; a resposta "OK…" é sucesso, "KO" = nome ou token errados):
    https://www.duckdns.org/update?domains=<nome>&token=<token>&ip=<IPv4 Wi-Fi deste telemóvel>
    ao arrancar o serviço, a cada 10 minutos e quando a rede muda (só se o IP mudou).
    Registo TXT: ...&txt=<valor>&verbose=true ; apagar: ...&txt=removed&clear=true
22. Conta ACME (Let's Encrypt, https://acme-v02.api.letsencrypt.org/directory):
    - Chave da conta EC P-256 criada uma vez (filesDir/acme/account.pk8).
    - JWK = {"crv":"P-256","kty":"EC","x":b64url(X 32 bytes),"y":b64url(Y 32 bytes)};
      thumbprint = b64url(SHA-256 desse JSON exatamente com as chaves por esta ordem e sem espaços).
    - Cada pedido é POST com "Content-Type: application/jose+json" e corpo
      {"protected": b64url(JSON), "payload": b64url(JSON) ou "" (POST-as-GET), "signature": b64url}
      em que protected = {"alg":"ES256","nonce":<último Replay-Nonce>,"url":<URL do pedido>} mais
      "jwk" (só em newAccount) ou "kid" (URL da conta, nos outros). A assinatura é
      Signature "SHA256withECDSA" sobre ascii(protected64 + "." + payload64), convertida de DER para
      64 bytes R||S (como no ponto 15). Cada resposta traz um novo Replay-Nonce; o primeiro vem de
      HEAD ao "newNonce" do diretório. Erro "urn:ietf:params:acme:error:badNonce" → repetir uma vez.
    - newAccount com payload {"termsOfServiceAgreed": true} (sem e-mail) → cabeçalho Location = kid.
23. Pedir o certificado para <nome>.duckdns.org:
    a) newOrder {"identifiers":[{"type":"dns","value":"<nome>.duckdns.org"}]} → Location = URL da
       encomenda; corpo com "authorizations" e "finalize".
    b) Para cada autorização (POST-as-GET): se "status" for "valid", seguir; senão escolher o desafio
       "type":"dns-01" → token e url. Valor TXT = b64url(SHA-256(token + "." + thumbprint)).
       Escrever no DuckDNS (ponto 21), esperar 60 s, POST {} ao url do desafio, e repetir
       POST-as-GET à autorização de 3 em 3 s até "valid" ("invalid" = falhou; máximo 3 minutos).
    c) Nova chave EC P-256 do servidor; CSR PKCS#10 (CN e SubjectAltName DNS = <nome>.duckdns.org,
       SHA256withECDSA) em DER. Sem bibliotecas novas: montar o DER à mão como já se faz no
       X509SelfSignedGenerator.
    d) Esperar a encomenda em "ready", POST ao "finalize" com {"csr": b64url(DER)}, esperar "valid",
       e POST-as-GET ao "certificate" com "Accept: application/pem-certificate-chain" → cadeia PEM
       (certificado + intermediário).
    e) SEMPRE no fim (mesmo com erro) apagar o TXT no DuckDNS.
    f) Guardar chave + cadeia (filesDir/acme/) e pôr na instância HTTPS escolhida: a cadeia enviada
       no TLS é a do Let's Encrypt completa. Recarregar o SSLContext dessa instância sem a parar.
24. Renovação: verificar 1 vez por dia (e ao arrancar); pedir novo quando faltarem < 30 dias ou não
    houver. Se falhar, tentar de novo daqui a 1 hora (o Let's Encrypt limita as falhas por hora).
    Mostrar o erro no ecrã Certificados.
25. GET /api/ping de QUALQUER instância que sirva a mesma pasta passa a dar também
    "secure_url": "https://<nome>.duckdns.org[:porta]/" (sem ":443"; a porta da instância com o
    certificado público) e "secure_public": true — só quando essa instância está ativa e tem um
    certificado válido; senão "secure_url": "" e "secure_public": false. A Baby Feed mostra então
    "Abre a página segura" com esse endereço, sem passos de instalar certificados.
26. O redirecionamento http→https (httpRedirectHttps), quando ligado nessa instância, vai para
    https://<nome>.duckdns.org[:porta] em vez do mesmo host.

TESTES — todos têm de passar:
- O registo devolve "recovery"; POST /api/recover com esse código em minúsculas e sem traços e uma
  nova palavra-passe → 200 com novo "recovery"; o token antigo dá 401 no_session.
- GET /api/ping → tem "push" com 87 caracteres; GET /sw.js → JavaScript (começa por "'use strict';");
  GET /push-icon.png → imagem PNG; o mesmo numa subpasta (ex.: /bebe/sw.js).
- POST /api/push/subscribe sem token → 401 no_session; com {"subscription":{"endpoint":"http://x"}}
  → 400 bad_subscription. POST /api/push/schedule {"events":[{"id":"t","at":<agora ms>,"title":"Olá",
  "body":"Teste"}]} com uma inscrição real do Chrome → chega a notificação em menos de 10 s, e o
  envio responde 201 (ver no dashboard).
- Teste da cifra (unitário, Robolectric/JUnit): gerar um par "telemóvel" P-256 + auth de 16 bytes,
  cifrar com o ponto 14, decifrar fazendo o caminho inverso (ECDH com a chave privada do telemóvel
  e a asPublicRaw do cabeçalho, mesmo HKDF) → tem de dar o payload seguido de 0x02.
- Teste do JWT: a assinatura R||S convertida de volta para DER verifica com a chave pública VAPID.
- Com nome e token DuckDNS válidos e o acordo aceite: "Pedir certificado agora" → em ~1–2 minutos o
  estado mostra a validade (90 dias); https://<nome>.duckdns.org:8443 abre sem aviso num telemóvel
  sem nenhum certificado instalado; GET /api/ping (porta 8080) → "secure_url" com esse endereço e
  "secure_public": true. Token errado → erro "nome ou token errados" (e o token não aparece em
  nenhum log). O TXT fica apagado no fim (dig TXT _acme-challenge.<nome>.duckdns.org vazio).
- Os ficheiros estáticos, /_api, /ca.crt, as rotas /api/ que já existiam e os scripts .py
  continuam a funcionar como antes.
```

Depois de o AI Studio aplicar:

1. Cria a conta grátis em [duckdns.org](https://www.duckdns.org) (entra com Google, GitHub…), cria um
   nome (ex.: `babycare-silva`) e copia o *token* do topo da página.
2. Na LocalHost → Certificados → *Certificado público*: escreve o nome e o token, aceita o acordo
   do Let's Encrypt e toca em **Pedir certificado agora** (1–2 minutos).
3. Nos telemóveis abre **`https://babycare-silva.duckdns.org:8443`** — sem instalar nenhum
   certificado — e entra na conta (no iPhone, adiciona ao ecrã principal a partir daí).
4. **Ajustes → Notificações** → aceita. Chega logo uma notificação de teste; o link **Testar** envia
   outra. O telemóvel da LocalHost precisa de internet.

Se o nome não abrir em casa, o router está a bloquear nomes públicos que apontam para IPs da rede
(proteção "DNS rebind"): nas definições do router, permite `duckdns.org` (ou desliga essa proteção).
Convém também fixar o IP da LocalHost no router (reserva DHCP).

## Prompt completo (LocalHost sem nada da Baby Feed)

Copia tudo o que está dentro do bloco abaixo e cola no AI Studio, no projeto da app LocalHost.

```text
Quero que esta app (servidor HTTP/HTTPS Android "LocalHost") sirva corretamente a web app
"Baby Feed Care": um único ficheiro index.html (já está na pasta servida) que precisa de uma API de
contas e sincronização e de HTTPS em que o iPhone confie. Não alteres a API /_api existente, o motor
Python, o mDNS nem o comportamento dos ficheiros estáticos. Usa só Kotlin e as bibliotecas que o
projeto já tem (Room, org.json, javax.crypto, java.security). Faz migração Room (versão 3 → 4) sem
apagar dados existentes.

PARTE 1 — API "Baby Feed" em /api/

1. Novo ficheiro server/BabyFeedApiHandler.kt, chamado no HttpServerEngine ANTES dos ficheiros
   estáticos e depois do tratamento de OPTIONS, quando o caminho (sem query) contém o segmento
   "/api/" (ex.: "/api/ping" ou "/bebe/api/ping"; usa o texto a partir de "/api/"). Liga-se por
   instância com um novo campo ServerInstance.babyFeedApiEnabled (por omissão true, com interruptor
   "API Baby Feed" no ServerEditorScreen).
2. Os dados NÃO dependem do serverId: são globais na app, para que a instância HTTP (porta 8080) e a
   HTTPS (porta 8443) que servem a mesma pasta partilhem as mesmas contas. Novas tabelas Room:
   - babyfeed_users(username TEXT PK, salt TEXT, hash TEXT, iterations INT, created INTEGER,
     recoverySalt TEXT, recoveryHash TEXT, recoveryIterations INT)
   - babyfeed_sessions(tokenHash TEXT PK, username TEXT, created INTEGER, seen INTEGER)
   - babyfeed_data(username TEXT PK, rev INTEGER, updated INTEGER, json TEXT)
3. Regras:
   - username: trim + minúsculas; tem de casar com ^[a-z0-9._-]{3,32}$, senão 400 "bad_name".
   - password: 6 a 128 caracteres, senão 400 "bad_password".
   - Hash: PBKDF2WithHmacSHA256, 240000 iterações, salt aleatório de 16 bytes, 32 bytes (hex).
     Comparação em tempo constante (MessageDigest.isEqual).
   - Token: 32 bytes aleatórios (SecureRandom) em base64url sem "=". Guardar só SHA-256(token) em
     hex. Sessões válidas 365 dias desde o último uso ("seen", atualizado no máximo 1 vez por dia).
   - Limite de tentativas: no máximo 8 falhas de login/registo por IP em 5 minutos → 429
     "too_many_attempts". Login com utilizador inexistente gasta o mesmo tempo (faz um PBKDF2 falso)
     e devolve 401 "wrong_login".
   - Corpo do pedido: JSON objeto; até 1 100 000 bytes (413 "too_big"); JSON inválido → 400
     "bad_json". O campo "data" do PUT até 1 000 000 bytes.
   - Todas as respostas: Content-Type "application/json; charset=utf-8", "Cache-Control: no-store",
     CORS como o resto do servidor. Sucesso: HTTP 200 com "ok": true. Erro: o código HTTP indicado e
     o corpo {"ok": false, "error": "<código>"} (os códigos são exatamente os da tabela).
   - Escritas atómicas (transação Room). PUT /api/data é atómico: lê rev, compara, grava.
4. Rotas (o token vem no cabeçalho "Authorization: Bearer <token>"):
   GET  /api/ping            → 200 {"ok":true,"accounts":true,"https":<porta>,"push":<chave>,
                                    "secure_url":<url ou "">,"secure_public":<bool>} (PARTE 5)
        "https" = porta de uma instância ATIVA com SSL que sirva a mesma pasta (folderUri) que esta;
        0 se não houver. "push" = chave pública VAPID (PARTE 4), "" se não houver.
   POST /api/register {"user","password"} → 200 {"ok":true,"token","user","recovery"}
        "recovery" = código de recuperação novo: 12 caracteres de "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        (SecureRandom) no formato XXXX-XXXX-XXXX. Guardar só o hash PBKDF2 do código normalizado
        (maiúsculas, só letras e algarismos).
        erros: 400 bad_name | 400 bad_password | 409 name_taken | 429 too_many_attempts
   POST /api/login    {"user","password"} → 200 {"ok":true,"token","user"}
        erros: 401 wrong_login | 429 too_many_attempts
   POST /api/logout   (Bearer)            → 200 {"ok":true} (apaga a sessão, mesmo sem token)
   GET  /api/data     (Bearer)            → 200 {"ok":true,"rev":n,"updated":ms,"data":<objeto ou null>}
        sem dados ainda: rev 0, updated 0, data null. Sem sessão válida: 401 no_session
   PUT  /api/data     (Bearer) {"rev":n,"data":{...}}
        se n == rev guardado → grava, rev+1, updated = agora → 200 {"ok":true,"rev","updated"}
        se n != rev guardado → 409 stale (sem gravar). "rev" não inteiro → 400 bad_rev.
        "data" não objeto → 400 bad_data. Sem sessão → 401 no_session.
   POST /api/recover {"user","code","password"} → 200 {"ok":true,"token","user","recovery"}
        Palavra-passe esquecida: normaliza o código (maiúsculas, sem espaços nem traços) e compara
        com o hash. Se certo: nova palavra-passe, NOVO código (devolvido), apaga todas as sessões do
        utilizador e cria uma nova. Erros: 401 wrong_code (utilizador ou código errados; conta para o
        limite de tentativas) | 400 bad_password | 429 too_many_attempts.
   POST /api/password {"password"} (Bearer) → 200 {"ok":true}
        Muda a palavra-passe; apaga as outras sessões do utilizador e mantém a atual.
        Erros: 400 bad_password | 401 no_session.
   POST /api/recovery (Bearer) → 200 {"ok":true,"recovery":"XXXX-XXXX-XXXX"} (substitui o código).
   Outra rota em /api/ → 404 not_found.

PARTE 2 — HTTPS em que o iPhone confie (necessário para manter o ecrã ligado)

O certificado autoassinado atual tem BasicConstraints cA=false: o iPhone não o deixa ativar em
Definições › Geral › Informações › Definições de confiança de certificados, por isso a página https
nunca é segura no iPhone. Substitui por uma autoridade local:
5. CertificateManager: criar UMA autoridade local da app (guardada no armazenamento interno, criada
   só uma vez e nunca regenerada automaticamente): RSA 2048, SHA256withRSA, CN "LocalHost local CA",
   validade 10 anos, BasicConstraints crítico cA=true pathLen=0, KeyUsage crítico keyCertSign +
   cRLSign + digitalSignature, SubjectKeyIdentifier.
6. O certificado de cada servidor passa a ser emitido por essa autoridade: CA:FALSE, KeyUsage
   digitalSignature + keyEncipherment, ExtendedKeyUsage serverAuth, AuthorityKeyIdentifier,
   SubjectAltName com todos os hostnames da instância + "localhost" + 127.0.0.1 + todos os IPv4
   atuais do dispositivo, validade 397 dias (o iPhone recusa mais de 825). A cadeia enviada no TLS é
   [certificado do servidor, autoridade]. Renovar automaticamente ao iniciar o servidor se faltarem
   menos de 30 dias ou se o IP do dispositivo mudou. Manter as opções de importar PKCS12/PEM.
7. Em TODAS as instâncias (HTTP e HTTPS) responder a GET /ca.crt com o certificado da autoridade em
   PEM, "Content-Type: application/x-x509-ca-cert" e
   "Content-Disposition: attachment; filename=\"localhost-ca.crt\"" (nunca a chave privada).
8. No ecrã de Certificados: botão "Partilhar certificado da autoridade" (Intent de partilha do .crt) e
   texto com os passos para iPhone: abrir http://<host>:8080/ca.crt no Safari › Definições › Geral ›
   VPN e gestão de dispositivos › Instalar › Definições › Geral › Informações › Definições de
   confiança de certificados › ativar "LocalHost local CA".

PARTE 3 — Funcionamento contínuo
9. Ao criar um servidor, sugerir 8080 para HTTP e 8443 para HTTPS (o Android não deixa portas < 1024).
10. Pedir ao utilizador para desligar a otimização de bateria da app (ACTION_REQUEST_IGNORE_BATTERY_
    OPTIMIZATIONS) para o serviço em primeiro plano não ser parado durante a noite.

PARTE 4 — Notificações no telemóvel com a Baby Feed fechada (Web Push)

Com o ecrã bloqueado o telemóvel congela a página, por isso a Baby Feed pede ao servidor que envie
os avisos ("Hora de trocar!", "Hora de mamar") à hora certa por Web Push (RFC 8030/8291/8292).
O LocalHost tem de: dar a chave pública, guardar as inscrições e os avisos de cada conta, servir o
service worker e enviar os avisos cifrados para o serviço de push do telemóvel (Google FCM, Apple,
Mozilla) quando chega a hora. Só java.security / javax.crypto / HttpsURLConnection / org.json;
nada de bibliotecas novas. Faz migração Room (versão atual → +1) sem apagar dados.

11. Novo ficheiro server/WebPushManager.kt (um só para a app, partilhado por todas as instâncias):
    - Chave VAPID: par EC P-256 (KeyPairGenerator "EC", ECGenParameterSpec("secp256r1")), criado
      UMA vez e guardado no armazenamento interno (filesDir/push/vapid.pk8 em PKCS#8 e vapid.pub em
      X.509). Chave pública "raw" = 0x04 || X (32 bytes) || Y (32 bytes), com X e Y de
      ECPublicKey.w.affineX/affineY convertidos para exatamente 32 bytes (tirar o 0x00 inicial do
      BigInteger.toByteArray ou completar com zeros à esquerda). publicKeyB64 = base64url sem "="
      dessa chave raw (87 caracteres).
    - Tabelas Room:
      babyfeed_push_subs(endpoint TEXT PK, username TEXT, p256dh TEXT, auth TEXT, added INTEGER)
      babyfeed_push_events(username TEXT, id TEXT, at INTEGER, title TEXT, body TEXT,
                           silent INTEGER, PRIMARY KEY(username, id))
12. Rotas novas no BabyFeedApiHandler (todas POST, Bearer obrigatório como /api/data; sem sessão
    válida → 401 no_session; respostas JSON como as outras rotas):
    GET  /api/ping → acrescentar "push": publicKeyB64 (ex.: {"ok":true,"accounts":true,
         "https":8443,"push":"BHqy…"}). Se o push estiver desligado, "push": "".
    POST /api/push/subscribe {"subscription":{"endpoint":"https://…","keys":{"p256dh","auth"}}}
         → 200 {"ok":true}. Validar: endpoint começa por "https://" e tem ≤ 1000 caracteres; p256dh
         decodifica (base64url) para 65 bytes; auth para ≥ 16 bytes; senão 400 bad_subscription.
         Um endpoint pertence a UMA conta: apagar esse endpoint de qualquer outro utilizador e
         gravar para este. No máximo 10 inscrições por utilizador (apagar as mais antigas).
    POST /api/push/unsubscribe {"endpoint"} → 200 {"ok":true} (apaga se for deste utilizador).
    POST /api/push/schedule {"events":[{"id","at","title","body","silent"}]} → 200 {"ok":true}
         "events" não lista → 400 bad_events. Para cada evento (no máximo 12 por pedido): id
         texto ≤ 64 (vazio → ignorar); "at" = hora em milissegundos desde 1970; se "at" não for
         número ou for ≤ 0 → APAGAR o evento (username, id); senão inserir ou substituir com
         title/body cortados a 200 caracteres e silent booleano. Manter no máximo 12 eventos por
         utilizador (os de "at" mais próximo).
13. Service worker e ícone, servidos por TODAS as instâncias com a API Baby Feed ligada, antes dos
    ficheiros estáticos (como o /ca.crt), em qualquer pasta: caminho (sem query) que acaba em
    "/sw.js" ou "/push-icon.png".
    - Se existir um ficheiro com esse nome na pasta pedida, servir o ficheiro normalmente.
    - Senão ler o index.html dessa mesma pasta (FolderSource.readRelativeText) e:
      /sw.js → o texto entre <script type="text/plain" id="sw-source"> e o </script> seguinte,
        com "Content-Type: text/javascript; charset=utf-8" e "Cache-Control: no-cache";
      /push-icon.png → os bytes base64 do atributo href="data:image/png;base64,…" do elemento com
        id="app-touch-icon", decodificados, "Content-Type: image/png".
      Se não encontrar → 404.
    - O redirecionamento http→https não se aplica a estes dois caminhos.
14. Cifra de cada mensagem (RFC 8291, "aes128gcm"), payload = JSON UTF-8
    {"title","body","tag","silent"} em que tag = parte do id antes de ":" (ex.: "swap:abc" → "swap"):
    a) uaPublic = base64url-decode(p256dh) (65 bytes); authSecret = base64url-decode(auth).
    b) Par EC P-256 efémero novo (asPrivate, asPublic); asPublicRaw = 0x04||X||Y (65 bytes).
    c) Chave pública do telemóvel: KeyFactory "EC" com ECPublicKeySpec(ECPoint(X, Y), params) em que
       X = uaPublic[1..32], Y = uaPublic[33..64] (BigInteger positivo) e params = os ECParameterSpec
       da chave efémera. shared = KeyAgreement "ECDH" (asPrivate, chave do telemóvel) → 32 bytes.
    d) HKDF-SHA256(salt, ikm, info, L): prk = HMAC-SHA256(key = salt, ikm);
       okm = HMAC-SHA256(key = prk, info || 0x01) cortado a L bytes (L ≤ 32).
    e) ikm = HKDF(authSecret, shared, "WebPush: info" || 0x00 || uaPublic || asPublicRaw, 32)
    f) salt = 16 bytes aleatórios (SecureRandom).
       cek = HKDF(salt, ikm, "Content-Encoding: aes128gcm" || 0x00, 16)
       nonce = HKDF(salt, ikm, "Content-Encoding: nonce" || 0x00, 12)
    g) cifrado = Cipher "AES/GCM/NoPadding", SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce),
       sobre payload || 0x02 (um só registo; a tag de 16 bytes fica no fim, como o Java devolve).
    h) Corpo = salt (16) || 00 00 10 00 (record size 4096, uint32 big-endian) || 0x41 (65) ||
       asPublicRaw (65) || cifrado.
15. Autorização VAPID (RFC 8292):
    - aud = esquema + "://" + host do endpoint (com ":porta" só se o endpoint tiver porta).
    - JWT: base64url('{"typ":"JWT","alg":"ES256"}') + "." + base64url('{"aud":"…","exp":<agora em
      segundos + 43200>,"sub":"mailto:babycare@example.com"}'), sem "=".
    - Assinatura: Signature "SHA256withECDSA" com a chave privada VAPID dá DER; converter para
      64 bytes R||S (cada um com exatamente 32 bytes: tirar 0x00 à esquerda ou completar com zeros)
      e base64url sem "=". O serviço da Apple e o FCM recusam a assinatura em DER.
    - Cabeçalho: "Authorization: vapid t=<jwt>.<assinatura>, k=<publicKeyB64>".
16. Envio: HttpsURLConnection POST para o endpoint (timeouts 10 s, NUNCA na thread principal) com
    "Content-Encoding: aes128gcm", "Content-Type: application/octet-stream", "TTL: 3600",
    "Urgency: high", Content-Length e o corpo do ponto 14. 201 (ou outro 2xx) = entregue;
    404 ou 410 = inscrição morta → apagar de babyfeed_push_subs; outros códigos → registar no
    TrafficMonitor/log com o código e o texto da resposta (para eu ver no dashboard porque falhou).
17. Agendador: enquanto o serviço em primeiro plano estiver ativo, de 5 em 5 segundos (corrotina em
    Dispatchers.IO), e também com um alarme AlarmManager.setExactAndAllowWhileIdle para o "at" mais
    próximo (o telemóvel do servidor pode estar em Doze; usar o PARTIAL_WAKE_LOCK que já existe
    durante o envio): ler os eventos com at ≤ agora. Os que têm agora − at > 3 600 000 ms
    (servidor esteve desligado) são só apagados. Os outros: enviar o payload a TODAS as inscrições
    desse utilizador e depois apagar o evento — exceto se nenhum envio chegou a ter resposta HTTP
    (sem rede): aí o evento fica para o ciclo seguinte (ver ponto 19).
18. Dashboard / Definições: mostrar "Notificações Baby Feed: N inscrições, M avisos agendados" e um
    botão "Enviar notificação de teste" (envia {"title":"Baby Feed Care","body":"Teste do LocalHost",
    "tag":"test","silent":false} a todas as inscrições) que mostra o código HTTP de cada envio.
19. O telemóvel do LocalHost precisa de internet (Wi-Fi com acesso à internet) para chegar ao FCM
    e à Apple; sem internet, registar o erro e tentar outra vez no ciclo seguinte enquanto
    agora − at ≤ 3 600 000 ms.

PARTE 5 — Certificado público, sem instalar nada nos telemóveis (DuckDNS + Let's Encrypt)

Os browsers só confiam sozinhos em certificados de autoridades públicas, e estas só os dão a nomes
de domínio públicos. Um nome grátis <nome>.duckdns.org aponta para o IP deste telemóvel na rede de
casa, e o Let's Encrypt dá-lhe um certificado validado por um registo DNS TXT (ACME DNS-01,
RFC 8555) que o DuckDNS escreve: não se abre nenhuma porta no router e nada fica acessível da
internet. Só java.security / javax.crypto / HttpsURLConnection / org.json.

20. Ecrã Certificados → secção "Certificado público (DuckDNS + Let's Encrypt)":
    - campos "Nome DuckDNS" (aceitar "babycare-silva", "babycare-silva.duckdns.org" ou com https://;
      guardar só o nome; tem de casar com ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$) e "Token DuckDNS"
      (o código do topo de duckdns.org; campo de palavra-passe, guardado só no armazenamento
      interno da app, NUNCA escrito em logs, no TrafficMonitor nem em URLs mostrados);
    - caixa "Aceito o acordo de subscritor do Let's Encrypt" com o link
      https://letsencrypt.org/repository/ (sem ela marcada não se pede certificado);
    - escolha da instância HTTPS que usa o certificado (por omissão a da porta 8443 da pasta da
      Baby Feed), botão "Pedir certificado agora", e o estado: IP publicado, validade do
      certificado, último erro.
21. DuckDNS (HTTPS GET, timeout 20 s; a resposta "OK…" é sucesso, "KO" = nome ou token errados):
    https://www.duckdns.org/update?domains=<nome>&token=<token>&ip=<IPv4 Wi-Fi deste telemóvel>
    ao arrancar o serviço, a cada 10 minutos e quando a rede muda (só se o IP mudou).
    Registo TXT: ...&txt=<valor>&verbose=true ; apagar: ...&txt=removed&clear=true
22. Conta ACME (Let's Encrypt, https://acme-v02.api.letsencrypt.org/directory):
    - Chave da conta EC P-256 criada uma vez (filesDir/acme/account.pk8).
    - JWK = {"crv":"P-256","kty":"EC","x":b64url(X 32 bytes),"y":b64url(Y 32 bytes)};
      thumbprint = b64url(SHA-256 desse JSON exatamente com as chaves por esta ordem e sem espaços).
    - Cada pedido é POST com "Content-Type: application/jose+json" e corpo
      {"protected": b64url(JSON), "payload": b64url(JSON) ou "" (POST-as-GET), "signature": b64url}
      em que protected = {"alg":"ES256","nonce":<último Replay-Nonce>,"url":<URL do pedido>} mais
      "jwk" (só em newAccount) ou "kid" (URL da conta, nos outros). A assinatura é
      Signature "SHA256withECDSA" sobre ascii(protected64 + "." + payload64), convertida de DER para
      64 bytes R||S (como no ponto 15). Cada resposta traz um novo Replay-Nonce; o primeiro vem de
      HEAD ao "newNonce" do diretório. Erro "urn:ietf:params:acme:error:badNonce" → repetir uma vez.
    - newAccount com payload {"termsOfServiceAgreed": true} (sem e-mail) → cabeçalho Location = kid.
23. Pedir o certificado para <nome>.duckdns.org:
    a) newOrder {"identifiers":[{"type":"dns","value":"<nome>.duckdns.org"}]} → Location = URL da
       encomenda; corpo com "authorizations" e "finalize".
    b) Para cada autorização (POST-as-GET): se "status" for "valid", seguir; senão escolher o desafio
       "type":"dns-01" → token e url. Valor TXT = b64url(SHA-256(token + "." + thumbprint)).
       Escrever no DuckDNS (ponto 21), esperar 60 s, POST {} ao url do desafio, e repetir
       POST-as-GET à autorização de 3 em 3 s até "valid" ("invalid" = falhou; máximo 3 minutos).
    c) Nova chave EC P-256 do servidor; CSR PKCS#10 (CN e SubjectAltName DNS = <nome>.duckdns.org,
       SHA256withECDSA) em DER. Sem bibliotecas novas: montar o DER à mão como já se faz no
       X509SelfSignedGenerator.
    d) Esperar a encomenda em "ready", POST ao "finalize" com {"csr": b64url(DER)}, esperar "valid",
       e POST-as-GET ao "certificate" com "Accept: application/pem-certificate-chain" → cadeia PEM
       (certificado + intermediário).
    e) SEMPRE no fim (mesmo com erro) apagar o TXT no DuckDNS.
    f) Guardar chave + cadeia (filesDir/acme/) e pôr na instância HTTPS escolhida: a cadeia enviada
       no TLS é a do Let's Encrypt completa. Recarregar o SSLContext dessa instância sem a parar.
24. Renovação: verificar 1 vez por dia (e ao arrancar); pedir novo quando faltarem < 30 dias ou não
    houver. Se falhar, tentar de novo daqui a 1 hora (o Let's Encrypt limita as falhas por hora).
    Mostrar o erro no ecrã Certificados.
25. GET /api/ping de QUALQUER instância que sirva a mesma pasta passa a dar também
    "secure_url": "https://<nome>.duckdns.org[:porta]/" (sem ":443"; a porta da instância com o
    certificado público) e "secure_public": true — só quando essa instância está ativa e tem um
    certificado válido; senão "secure_url": "" e "secure_public": false. A Baby Feed mostra então
    "Abre a página segura" com esse endereço, sem passos de instalar certificados.
26. O redirecionamento http→https (httpRedirectHttps), quando ligado nessa instância, vai para
    https://<nome>.duckdns.org[:porta] em vez do mesmo host.

TESTES (no ecrã de teste da app ou com curl) — todos têm de passar:
- GET /api/ping → {"ok":true,"accounts":true,"https":8443} quando a instância 8443 serve a mesma pasta.
- POST /api/register {"user":"Familia","password":"segredo1"} → 200, "user":"familia".
- Repetir o registo → 409 name_taken. {"user":"a",...} → 400 bad_name.
- POST /api/login com palavra-passe errada → 401 wrong_login; 9.ª falha seguida → 429.
- GET /api/data com o token → rev 0, data null. PUT {"rev":0,"data":{"x":1}} → rev 1.
- PUT {"rev":0,...} outra vez → 409 stale. GET → rev 1, data {"x":1}.
- O mesmo token funciona na porta 8080 e na 8443.
- POST /api/logout → depois GET /api/data → 401 no_session.
- O registo devolve "recovery". POST /api/recover com esse código em minúsculas e sem traços e
  uma nova palavra-passe → 200 com novo "recovery"; o token antigo passa a dar 401 no_session; a
  palavra-passe antiga dá 401 wrong_login; o código antigo dá 401 wrong_code.
- POST /api/password com {"password":"x"} → 400 bad_password; com uma válida → 200, e o token de
  outro login do mesmo utilizador passa a dar 401 no_session.
- GET /ca.crt → PEM com "CA:TRUE"; o certificado da porta 8443 valida contra ele
  (openssl verify -CAfile ca.crt) e tem SAN com babycare.local e o IP do telemóvel.
- GET /api/ping → tem "push" com 87 caracteres; GET /sw.js → JavaScript (começa por "'use strict';");
  GET /push-icon.png → imagem PNG; o mesmo numa subpasta (ex.: /bebe/sw.js).
- POST /api/push/subscribe sem token → 401 no_session; com {"subscription":{"endpoint":"http://x"}}
  → 400 bad_subscription. POST /api/push/schedule {"events":[{"id":"t","at":<agora ms>,"title":"Olá",
  "body":"Teste"}]} com uma inscrição real do Chrome → chega a notificação em menos de 10 s, e o
  envio responde 201 (ver no dashboard).
- Teste da cifra (unitário, Robolectric/JUnit): gerar um par "telemóvel" P-256 + auth de 16 bytes,
  cifrar com o ponto 14, decifrar fazendo o caminho inverso (ECDH com a chave privada do telemóvel
  e a asPublicRaw do cabeçalho, mesmo HKDF) → tem de dar o payload seguido de 0x02.
- Teste do JWT: a assinatura R||S convertida de volta para DER verifica com a chave pública VAPID.
- Com nome e token DuckDNS válidos e o acordo aceite: "Pedir certificado agora" → em ~1–2 minutos o
  estado mostra a validade (90 dias); https://<nome>.duckdns.org:8443 abre sem aviso num telemóvel
  sem nenhum certificado instalado; GET /api/ping (porta 8080) → "secure_url" com esse endereço e
  "secure_public": true. Token errado → erro "nome ou token errados" (e o token não aparece em
  nenhum log). O TXT fica apagado no fim (dig TXT _acme-challenge.<nome>.duckdns.org vazio).
- Os ficheiros estáticos, /_api e os scripts .py continuam a funcionar como antes.
```

## Depois de o AI Studio aplicar as alterações

1. Na app LocalHost, cria (ou edita) duas instâncias para a pasta onde está o `index.html` da
   Baby Feed, ambas com o endereço `babycare.local`:
   - **HTTP** na porta **8080**;
   - **HTTPS** na porta **8443**, com o certificado gerado (vai ser emitido pela autoridade local).
2. Abre `http://babycare.local:8080/api/ping`: deve mostrar `"accounts":true,"https":8443`.
3. No iPhone instala o certificado em `http://babycare.local:8080/ca.crt` (os passos aparecem também
   na Baby Feed em Ajustes → Manter o ecrã ligado → Como?) e passa a usar
   `https://babycare.local:8443`.

A Baby Feed não precisa de nenhuma alteração para isto: já fala exatamente este protocolo.
