# Prompt para o Google AI Studio (app LocalHost)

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
   - babyfeed_users(username TEXT PK, salt TEXT, hash TEXT, iterations INT, created INTEGER)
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
   GET  /api/ping            → 200 {"ok":true,"accounts":true,"https":<porta>}
        "https" = porta de uma instância ATIVA com SSL que sirva a mesma pasta (folderUri) que esta;
        0 se não houver.
   POST /api/register {"user","password"} → 200 {"ok":true,"token","user"}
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

TESTES (no ecrã de teste da app ou com curl) — todos têm de passar:
- GET /api/ping → {"ok":true,"accounts":true,"https":8443} quando a instância 8443 serve a mesma pasta.
- POST /api/register {"user":"Familia","password":"segredo1"} → 200, "user":"familia".
- Repetir o registo → 409 name_taken. {"user":"a",...} → 400 bad_name.
- POST /api/login com palavra-passe errada → 401 wrong_login; 9.ª falha seguida → 429.
- GET /api/data com o token → rev 0, data null. PUT {"rev":0,"data":{"x":1}} → rev 1.
- PUT {"rev":0,...} outra vez → 409 stale. GET → rev 1, data {"x":1}.
- O mesmo token funciona na porta 8080 e na 8443.
- POST /api/logout → depois GET /api/data → 401 no_session.
- GET /ca.crt → PEM com "CA:TRUE"; o certificado da porta 8443 valida contra ele
  (openssl verify -CAfile ca.crt) e tem SAN com babycare.local e o IP do telemóvel.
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
