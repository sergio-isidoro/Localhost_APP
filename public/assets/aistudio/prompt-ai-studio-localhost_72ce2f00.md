# Prompt para o Google AI Studio (app LocalHost)

Há dois blocos: o primeiro só com o que falta à LocalHost que está na pasta `APP/`; o segundo é o
pedido completo, para uma LocalHost sem nada da Baby Feed.

## A tua LocalHost atual (pasta `APP/`, 22/11): só o que falta

A versão da pasta `APP/` já tem a API de contas e sincronização, a recuperação de palavra-passe,
as notificações (Web Push), o `/sw.js` (que agora também guarda a cópia da app para abrir sem
rede) e o certificado público DuckDNS + Let's Encrypt. Faltam cinco coisas:

1. **Os limites continuam pequenos.** `MAX_DATA_BYTES` é 1 000 000 e `MAX_BODY_BYTES` 1 100 000 no
   `BabyFeedApiHandler`, e o servidor HTTP corta pedidos acima de 2 MB (`maxBodyBytes` em
   `HttpServerEngine`). Com as fotografias do diário, a sincronização passa a falhar com
   `413 too_big`. O Python e o Node aceitam 4 MB.
2. **Guarda tudo dentro da app, não na pasta do site.** Contas, sessões, dados, inscrições e avisos
   das notificações estão na base de dados Room. A chave VAPID, os certificados e a conta ACME estão
   em `filesDir`. Se a app for desinstalada ou os dados forem limpos, perde-se tudo, e não há como
   fazer cópia de segurança. Além disso, as contas são as mesmas para todos os sites servidos pela
   LocalHost.
3. **A pasta do site é aberta só para leitura.** `takePersistableUriPermission` só pede
   `FLAG_GRANT_READ_URI_PERMISSION`, por isso a LocalHost não consegue escrever nessa pasta.
4. **Não há onde guardar ficheiros enviados** (fotografias, PDF…). O backend genérico `/_api` só
   guarda JSON, também na Room.
5. **Faltam as rotas `/api/files/<nome>` da Baby Feed.** A app passou a enviar cada fotografia do
   diário como ficheiro, **na qualidade original** (a fotografia tal como o telemóvel a tirou, até
   20 MB), mais uma cópia pequena `<nome>.thumb.jpg` para a lista; os dados sincronizados só levam
   o nome. Quando o servidor responde ao `/api/ping` com `"files": true` e `"files_max": 20000000`,
   as fotografias vão para `localhost-data/files/babycare/`. Enquanto a LocalHost não tiver estas
   rotas, só a cópia pequena (≈ 40 KB) vai dentro dos dados (`localhost-data/babycare/data/*.json`)
   e o original fica apenas no telemóvel que tirou a fotografia — é por isso que noutros telemóveis
   a fotografia aparece com pouca qualidade.

Cola este bloco no AI Studio:

```text
A app LocalHost já serve a web app "Baby Feed Care" com a API /api/ (BabyFeedApiHandler), Web Push
(WebPushManager), /sw.js, /ca.crt, DuckDNS + Let's Encrypt e o backend genérico /_api
(LocalBackendHandler). Muda SÓ o que está abaixo, sem estragar o que já funciona. Usa só Kotlin e o
que o projeto já tem (Room, org.json, javax.crypto, java.security, coroutines, DocumentsContract).

A) GUARDAR TUDO NA PASTA DO SITE
Cada instância (ServerInstance) serve uma pasta, LOCAL_DIR (caminho de ficheiros) ou SAF_TREE
(content://). Todos os dados dessa instância passam a ficar DENTRO dessa pasta, numa subpasta
chamada "localhost-data", em ficheiros normais, para eu poder copiar a pasta inteira como cópia de
segurança ou levá-la para outro servidor. Instâncias que servem a mesma pasta partilham os mesmos
ficheiros (é o que já acontece hoje com as contas da Baby Feed).

Estrutura (igual à do servidor Python da Baby Feed, para a pasta servir aos dois):
  <site>/localhost-data/babycare/users.json
      {"<nome>": {"salt": hex, "hash": hex, "iterations": 240000, "created": ms,
                  "recovery": {"salt": hex, "hash": hex, "iterations": 240000}}}
  <site>/localhost-data/babycare/sessions.json
      {"<sha256 hex do token>": {"user": "<nome>", "created": ms, "seen": ms}}
  <site>/localhost-data/babycare/data/<primeiros 32 caracteres hex de sha256(nome UTF-8)>.json
      {"rev": n, "updated": ms, "data": <o JSON que a app enviou, tal e qual>}
  <site>/localhost-data/babycare/push/vapid.pem
      chave privada VAPID EC P-256 em PEM PKCS#8 ("-----BEGIN PRIVATE KEY-----"); a pública
      calcula-se dela. Uma chave por pasta.
  <site>/localhost-data/babycare/push/state.json
      {"subs": {"<nome>": [{"endpoint", "keys": {"p256dh", "auth"}, "added": ms}]},
       "events": {"<nome>": {"<id>": {"at": ms, "title", "body", "silent": bool}}}}
  <site>/localhost-data/backend/users.json, sessions.json e collections/<coleção>.json
      o que hoje está nas tabelas server_users, server_sessions e server_data_records dessa
      instância (as coleções como {"<chave>": {"owner", "payload", "createdAt", "updatedAt"}}).
  <site>/localhost-data/files/babycare/<primeiros 32 hex de sha256(nome)>/<ficheiro>
      as fotografias do diário da Baby Feed (ponto E), os bytes tal e qual.
  <site>/localhost-data/files/<utilizador do /_api ou "public">/...
      os ficheiros enviados pelo /_api (ponto C).

Regras:
1. Escrita atómica: escrever "<nome>.tmp" na mesma pasta, depois apagar o antigo e mudar o nome do
   .tmp (LOCAL_DIR: File.renameTo; SAF: DocumentsContract.createDocument para o .tmp,
   openOutputStream(uri, "wt"), deleteDocument do antigo, renameDocument). Ao ler, se o ficheiro
   faltar mas existir o .tmp, usar o .tmp. Nunca deixar um ficheiro meio escrito como o principal.
2. Um Mutex por pasta de site à volta de cada ler-alterar-gravar (registo, login, sessões, PUT de
   dados com a comparação do "rev", push). PUT /api/data continua atómico: lê rev, compara (409
   stale se não bater), grava rev+1.
3. Cache em memória de users.json e sessions.json por pasta (voltar a ler se a data de modificação
   do ficheiro mudou), para o login e cada pedido com token não lerem o SAF de cada vez. O
   "seen" das sessões só é gravado se tiver passado mais de 1 dia (como hoje).
4. Proteção: NENHUM pedido HTTP pode ler ou listar a pasta "localhost-data" (qualquer caminho em
   que um dos segmentos seja "localhost-data", em qualquer método, com ou sem barra final) → 404,
   antes dos ficheiros estáticos, das listagens de pasta e dos scripts Python. Também não aparece
   nas listagens de pasta.
5. Migração (uma vez, no arranque, para cada pasta com a API Baby Feed ou /_api ligada): se
   <site>/localhost-data/babycare/users.json ainda não existir, exportar da Room as tabelas
   babyfeed_users (com a recuperação), babyfeed_sessions, babyfeed_data (o campo json vai como
   "data", já como objeto JSON), babyfeed_push_subs e babyfeed_push_events para os ficheiros acima;
   a chave VAPID atual de filesDir/push vai para push/vapid.pem (assim as inscrições continuam a
   valer). O mesmo para o /_api: server_users, server_sessions e server_data_records dessa
   instância → localhost-data/backend/. NÃO apagar as tabelas Room (ficam como cópia); depois da
   migração a Baby Feed e o /_api usam só os ficheiros. Se houver várias pastas, cada uma recebe a
   sua cópia das contas da Baby Feed.
6. Permissão: ao escolher a pasta (ServerEditorScreen / onFolderPickedFromSaf), pedir
   takePersistableUriPermission com FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_WRITE_URI_PERMISSION.
   Para as pastas já escolhidas antes (só leitura): se a escrita falhar com SecurityException,
   mostrar no dashboard e no editor do servidor "Volta a escolher a pasta para dar permissão de
   escrita" com um botão que abre o seletor, e a API responde 503 {"ok":false,"error":"storage"}
   (a Baby Feed mostra "Sem ligação ao servidor" e tenta depois, sem perder nada).
7. As pastas criadas pela própria app (provisionDemoFolder em filesDir/sites) usam o mesmo
   esquema, com File em vez de SAF.
8. Os certificados (filesDir/certs) e a conta ACME (filesDir/acme) podem continuar onde estão:
   são da app, não de um site. O token do DuckDNS nunca vai para a pasta do site.

B) LIMITES DA BABY FEED (a história completa do bebé e as fotografias pequenas do diário vêm dentro
   dos dados): no BabyFeedApiHandler, MAX_BODY_BYTES = 4 200 000 e MAX_DATA_BYTES = 4 000 000; no
   HttpServerEngine, maxBodyBytes = 25 * 1024 * 1024 (para o ponto C) e corpos até esse tamanho
   lidos sem guardar cópias desnecessárias em memória.

C) FICHEIROS ENVIADOS (anexos: fotografias, PDF, …) no backend genérico /_api, guardados na pasta
   do site em <site>/localhost-data/files/<utilizador ou "public">/<nome>:
   - PUT /_api/files/<nome> (sessão do /_api obrigatória; corpo = bytes do ficheiro; até 20 MB) →
     200 {"ok":true,"name","size","type","updated"}. O Content-Type do pedido fica guardado num
     ficheiro "<nome>.meta.json" ao lado ({"type","size","updated"}). <nome>: só letras,
     algarismos, ".", "_", "-" e até 2 subpastas ("fotos/2026-11-22.jpg"); nada de "..", "\",
     ":" nem nomes começados por "."; até 120 caracteres → senão 400 bad_name. Acima de 20 MB →
     413 too_big.
   - GET /_api/files → {"ok":true,"files":[{"name","size","type","updated"}]} (só os do utilizador).
   - GET /_api/files/<nome> → os bytes com o Content-Type guardado (e Range para vídeos);
     DELETE /_api/files/<nome> → {"ok":true}.
   - Sem sessão → 401; o mesmo nome de outro utilizador nunca é acessível.
   - Escrita atómica como no ponto A1; o Mutex do ponto A2.
   - Acrescentar estas rotas à lista "endpoints" que GET /_api devolve.

E) FICHEIROS DA BABY FEED (fotografias do diário) no BabyFeedApiHandler, iguais aos do servidor
   Python (rotas com o token "Authorization: Bearer", como /api/data):
   - GET /api/ping passa a devolver também "files": true e "files_max": 20000000 (o limite por
     ficheiro, em bytes; a app reduz antes de enviar uma fotografia maior do que isto).
   - PUT /api/files/<nome> (corpo = os bytes do ficheiro, Content-Type image/jpeg, image/png ou
     image/webp; até 20 000 000 bytes, senão 413 too_big; corpo vazio → 400 empty). Os bytes são
     gravados tal e qual: nunca reduzir, recomprimir nem converter a imagem. O corpo é lido em
     streaming direto para o ficheiro .tmp (não em memória inteira) e o servidor HTTP aceita corpos
     até 25 MB nestas rotas (o maxBodyBytes do ponto B). Grava em
     <site>/localhost-data/files/babycare/<id>/<nome>, onde <id> = os primeiros 32 caracteres hex
     de sha256(nome do utilizador em UTF-8) (o mesmo de data/<id>.json). Substitui se já existir.
     → 200 {"ok":true,"name":"<nome>","size":n,"updated":ms}
   - GET /api/files/<nome> → 200 com os bytes, Content-Type pela extensão (.jpg/.jpeg image/jpeg,
     .png image/png, .webp image/webp, .pdf application/pdf, .zip application/zip, outros
     application/octet-stream), "Cache-Control: no-store"; não existe → 404 {"ok":false,"error":"no_file"}.
   - DELETE /api/files/<nome> → 200 {"ok":true} (também se já não existir).
   - GET /api/files → 200 {"ok":true,"files":[{"name","size","updated"}]} (só os desse utilizador,
     sem os .tmp).
   - <nome> vem com percent-encoding (descodificar uma vez) e tem de casar com
     ^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}$ e não começar por ".tmp-" → senão 400 bad_name. Nunca
     subpastas. Sem sessão → 401 no_session. Um utilizador nunca vê os ficheiros de outro.
   - Escrita atómica como no ponto A1, o Mutex do ponto A2, e a pasta continua protegida (A4).
   - O servidor HTTP tem de aceitar o método DELETE em /api/ (e no CORS: Access-Control-Allow-Methods
     com GET, POST, PUT, DELETE, OPTIONS).

D) DASHBOARD
   - Em cada servidor: "Dados em <pasta>/localhost-data" com o espaço ocupado e o número de
     contas Baby Feed; um aviso se a pasta não tiver permissão de escrita (ponto A6).
   - O ecrã Armazenamento (StorageScreen) mostra também localhost-data/files por site.

TESTES — todos têm de passar:
- Depois de atualizar, a pasta do site tem localhost-data/babycare/users.json com as contas que já
  existiam; a Baby Feed continua a entrar com as mesmas palavras-passe e vê os mesmos dados, sem
  voltar a pedir login. As notificações continuam a chegar (mesma chave VAPID).
- GET /localhost-data/babycare/users.json, GET /localhost-data/ e GET /bebe/localhost-data/x →
  404 (também em https e com %2F ou maiúsculas trocadas no caminho).
- PUT /api/data com "data" de 3 000 000 bytes → 200; com 4 100 000 → 413 too_big; dois PUT com o
  mesmo "rev" → o segundo dá 409 stale.
- Registar uma conta → aparece em users.json (sem a palavra-passe, só salt e hash); copiar a pasta
  localhost-data/babycare para o PC (e localhost-data/files/babycare para <essa pasta>/files) e
  arrancar o servidor Python com --data <essa pasta> → a mesma conta entra, vê os mesmos dados e
  as fotografias do diário.
- Desligar e voltar a ligar o servidor a meio de muitos PUT seguidos → users.json e os ficheiros
  de dados continuam JSON válido (nunca meio escritos).
- Uma pasta escolhida só com leitura → a API responde 503 storage e o dashboard mostra o aviso;
  voltar a escolher a pasta → passa a funcionar.
- GET /api/ping → tem "files": true. Com a Baby Feed: criar um momento no Diário com fotografia →
  aparece <site>/localhost-data/files/babycare/<32 hex>/diary-<…>.jpg (abre como imagem) e o
  ficheiro data/<32 hex>.json só tem "photo_file" (sem a fotografia em base64); noutro telemóvel
  com a mesma conta a fotografia aparece no Diário; trocar a fotografia ou apagar o momento →
  o ficheiro antigo desaparece. Uma fotografia de 12 MB tirada pelo telemóvel → o ficheiro
  diary-<…>.jpg na pasta tem os mesmos 12 MB (mesmo tamanho e mesmos bytes do original), e há ao
  lado diary-<…>.thumb.jpg pequeno; noutro telemóvel, tocar na fotografia no Diário mostra
  "Fotografia original · 12,0 MB". PUT /api/files/x.jpg com 15 000 000 bytes → 200; com
  20 100 000 bytes → 413 too_big; nome
  "..%2Fx.jpg" ou ".x" → 400 bad_name; sem token → 401.
- PUT /_api/files/fotos/teste.jpg (com sessão do /_api) com uma imagem de 3 MB → 200; o ficheiro
  aparece em <site>/localhost-data/files/<utilizador>/fotos/teste.jpg; GET devolve os mesmos
  bytes com image/jpeg; sem sessão → 401; nome "../x" → 400 bad_name.
- Os ficheiros estáticos, /_api/auth e /_api/data, /ca.crt, /sw.js, /push-icon.png, as rotas /api/
  e os scripts .py continuam a funcionar como antes.
```

Depois de o AI Studio aplicar:

1. Instala a nova versão no telemóvel da LocalHost e abre-a uma vez: a migração copia as contas
   para `localhost-data` dentro da pasta do site.
2. Se a pasta tinha sido escolhida antes desta versão, a LocalHost pede para a escolheres outra vez
   (para poder escrever). Escolhe a mesma pasta.
3. Confirma num computador ou no gestor de ficheiros que existe
   `<pasta do site>/localhost-data/babycare/users.json`, e que
   `https://<servidor>/localhost-data/babycare/users.json` dá **404**.
4. Na Baby Feed, abre o Diário uma vez com a conta: as fotografias que já existiam são enviadas
   como ficheiros e passam a aparecer em `localhost-data/files/babycare/<32 hex>/`.
5. Faz cópia de segurança dessa pasta `localhost-data` de vez em quando: tem as contas, os dados e
   as fotografias do diário.

## Prompt completo (LocalHost sem nada da Baby Feed)

Copia tudo o que está dentro do bloco abaixo e cola no AI Studio, no projeto da app LocalHost.

```text
Quero que esta app (servidor HTTP/HTTPS Android "LocalHost") sirva corretamente a web app
"Baby Feed Care": um único ficheiro index.html (já está na pasta servida) que precisa de uma API de
contas e sincronização e de HTTPS em que o iPhone confie. Não alteres a API /_api existente, o motor
Python, o mDNS nem o comportamento dos ficheiros estáticos. Usa só Kotlin e as bibliotecas que o
projeto já tem (Room, org.json, javax.crypto, java.security). Faz migração Room (versão 3 → 4) sem
apagar dados existentes.

ARMAZENAMENTO: onde abaixo se fala de tabelas Room ou de filesDir para as contas, sessões, dados,
inscrições e avisos das notificações da Baby Feed, guarda antes em ficheiros JSON DENTRO da pasta
do site, em <site>/localhost-data/babycare/ (users.json, sessions.json, data/<32 hex de
sha256(nome)>.json, push/vapid.pem, push/state.json), com escrita atómica (.tmp e mudança de
nome), um Mutex por pasta, a pasta "localhost-data" protegida (qualquer pedido HTTP com esse
segmento → 404) e a pasta SAF escolhida com permissão de leitura E escrita — exatamente como no
bloco "A tua LocalHost atual", pontos A, C e E, que também se aplicam aqui. As fotografias do
diário vão para <site>/localhost-data/files/babycare/<32 hex>/ pelas rotas /api/files (ponto E).

PARTE 1 — API "Baby Feed" em /api/

1. Novo ficheiro server/BabyFeedApiHandler.kt, chamado no HttpServerEngine ANTES dos ficheiros
   estáticos e depois do tratamento de OPTIONS, quando o caminho (sem query) contém o segmento
   "/api/" (ex.: "/api/ping" ou "/bebe/api/ping"; usa o texto a partir de "/api/"). Liga-se por
   instância com um novo campo ServerInstance.babyFeedApiEnabled (por omissão true, com interruptor
   "API Baby Feed" no ServerEditorScreen).
2. Os dados NÃO dependem do serverId: ficam na pasta do site (ver ARMAZENAMENTO), para que a
   instância HTTP (porta 8080) e a HTTPS (porta 8443) que servem a mesma pasta partilhem as mesmas
   contas. Campos (em users.json, sessions.json e data/*.json em vez de tabelas Room):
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
   - Corpo do pedido: JSON objeto; até 4 200 000 bytes (413 "too_big"); JSON inválido → 400
     "bad_json". O campo "data" do PUT até 4 000 000 bytes.
   - Todas as respostas: Content-Type "application/json; charset=utf-8", "Cache-Control: no-store",
     CORS como o resto do servidor. Sucesso: HTTP 200 com "ok": true. Erro: o código HTTP indicado e
     o corpo {"ok": false, "error": "<código>"} (os códigos são exatamente os da tabela).
   - Escritas atómicas (.tmp e mudança de nome, Mutex por pasta). PUT /api/data é atómico: lê rev,
     compara, grava.
4. Rotas (o token vem no cabeçalho "Authorization: Bearer <token>"):
   GET  /api/ping            → 200 {"ok":true,"accounts":true,"https":<porta>,"push":<chave>,
                                    "secure_url":<url ou "">,"secure_public":<bool>,"files":true,
                                    "files_max":20000000}
                                    (PARTE 5; "files" = as rotas /api/files abaixo)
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
   PUT|GET|DELETE /api/files/<nome> e GET /api/files (Bearer) → as fotografias do diário, como no
        ponto E do bloco "A tua LocalHost atual" (até 20 000 000 bytes por ficheiro, gravados tal e
        qual, sem recomprimir; nome
        ^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}$, em <site>/localhost-data/files/babycare/<32 hex>/).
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
- As contas e os dados aparecem em <site>/localhost-data/babycare/ e
  GET /localhost-data/babycare/users.json → 404.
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
