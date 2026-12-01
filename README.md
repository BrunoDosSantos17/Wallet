# 💼 Wallet App

## Operação manual com moeda — em revisão local

Integração `wallet-currency-integration`, tentativa 1/3, no projeto existente
`/ferramentas/Wallet`; aguardando QA/Validador desta integração, sem publicação.
Origem `transaction-currency-validation` aprovada localmente (9,5/10) permanece
preservada; essa aprovação não substitui a revisão da integração atual. Contrato:
`/ferramentas/Wallet_SDD/architecture/INTEGRATION.md`.

- `GET /transactions/options`: catálogo backend de tipos e moedas BRL/USD.
- POST manual exige `currency`, `assetType` do catálogo, data válida e preço positivo
  de até duas casas; quantidade admite frações. Importação mantém a precisão
  existente. O layout Movimentação reconhece BRL pelo formato da célula do preço
  unitário. O layout legado continua com moeda desconhecida.
- USD sobre saldo BRL retorna desafio409 sem gravar. Confirmação CURRENT reconsulta
  USD/BRL no servidor; MANUAL exige taxa positiva de até duas casas. GET
  `/transactions/exchange-rate` é somente prévia decimal exata em string.
- Confirmar revalida contexto/versão sob lock; falha não grava, confirmação obsoleta
  é rejeitada. Response preserva I2 e acrescenta currency efetiva, originalCurrency,
  originalPrice e exchangeRate. Taxa exata persistida; preço convertido segue oito
  casas HALF_UP já existentes. Não há conversão inversa automática.
- V6/V7 são migrations locais, NÃO aplicadas em banco real. V6 adiciona colunas
  nullable sem inventar moeda do legado. Saldo legado de moeda
  desconhecida exige reconciliação fora de escopo. Saldo zero/nova posição inicia
  na moeda informada. Moeda de custo não qualifica cotação/resumo: não há promessa
  de patrimônio multimoeda consolidado nem conversão de mercado nesta task.
- V7 registra `asset.quoteCurrency` nullable sem backfill. Somente preço BRL
  explícito válido do provider entra no DTO/resumo; moeda do custo não qualifica
  cotação. Cotação rejeitada preserva último BRL comprovado/hora; mercado sem
  proveniência fica indisponível e `avisos` informa `PatrimonioParcial`.
- H2 comprova integração básica, não migração/constraints/locks PostgreSQL. Fixture
  PG17 descartável e evidências desta integração:
  `/ferramentas/docs/ai/runs/wallet-currency-integration/`. Não iniciar app no
  datasource padrão nem aplicar migrations em banco real para testá-las.

A REST API for managing investment wallets, built with Spring Boot. It allows users to create wallets, register BUY/SELL transactions on assets, and track positions with real-time price data via the [Brapi](https://brapi.dev) integration.

The API documentation is available through **Scalar** and is generated from the OpenAPI specification.

## 🚀 Technologies

- Java 25
- Spring Boot 4.0.1
- Spring Data JPA
- Springdoc OpenAPI
- Scalar API Reference
- PostgreSQL
- Flyway (schema migrations)
- H2 (tests)
- Lombok
- Maven

## ⚙️ Getting Started

### Prerequisites

- Java 25+
- Docker & Docker Compose
- A [Brapi](https://brapi.dev) API token

### 1. Start the database

```bash
docker-compose -f src/main/resources/docker/docker-compose.yml up -d
```

### 2. Set the environment variable

Create a `.env` file or export the variable:

```env
BRAPI_TOKEN=your_token_here
```

### 3. Run the application

```bash
./mvnw spring-boot:run
```

The API will be available at `http://localhost:8080`.

### Database migrations

Flyway creates and upgrades the PostgreSQL schema on application startup. The
initial `src/main/resources/db/migration/V1__create_initial_schema.sql` is a
complete schema for a **new, empty database**; Hibernate only validates it.
Flyway records applied versions and checksums in `flyway_schema_history`.

Existing non-empty databases without Flyway history are not automatically
baselined or recreated. This version does not migrate their data. To start over,
explicitly select and confirm the database/schema to replace, stop writers, and
recreate only that target before starting the application. This destroys its
contents. Never point tests or destructive commands at a database containing
data you want to keep. Legacy manual scripts are preserved in
`src/main/resources/db/legacy-migration` and are not run by Flyway.

For later schema changes, add a new `V2__description.sql`, `V3__description.sql`,
etc. under `db/migration`; never edit an already applied migration. Review and
test it against an isolated PostgreSQL database before deployment. Flyway clean
is disabled. Do not use `repair` to hide checksum or migration failures; first
investigate the cause and determine a reviewed recovery procedure.

PostgreSQL integration tests require an isolated, disposable database supplied by
`C3_TEST_DB_URL`, with `C3_TEST_DB_USER` and `DB_PASSWORD`. The PostgreSQL tests
run migrations and validate the mappings; the H2 test profile uses Hibernate
separately and does not validate PostgreSQL migrations.

The JDBC URL guard requires a database named `wallet_test` or
`wallet_test_<suffix>`, without URL parameters. This is a safety check, **not**
proof that a database contains no personal data: provision an empty disposable
database with test-only credentials and never point it to a real environment.
Tests create, update and delete records and schemas in the target database.
The CI workflow starts PostgreSQL 17 and runs the required T1 integration tests
with a check that none were skipped. For a local disposable instance:

```bash
export C3_TEST_DB_URL=jdbc:postgresql://localhost:5432/wallet_test
export C3_TEST_DB_USER=wallet_test
export DB_PASSWORD='<test-only-password>'
mvn -Dtest=FinancialPrecisionTest,PostgresPrecisionLimitsTest,TransactionConcurrencyTest,WalletLifecycleTest,FlywaySchemaPostgresTest test
mvn clean install
```

`DELETE /wallet/{id}` removes that wallet's positions, transactions and dividend
records in one transaction: the application deletes dividends first, then database
foreign-key cascades remove positions and transactions. Direct deletion of a
position with dividends remains blocked. Shared assets and other wallets are
preserved. This behavior requires Flyway migration V5; review and authorize
its deployment separately before using it in an existing database.

### Estimated income synchronization

`POST /dividendos/posicoes/{id}/sincronizar?inicio=YYYY-MM-DD` synchronizes
Brazilian stock dividends/JCP or FII income through today. It uses Brapi's
unadjusted per-unit value and transaction quantities through the record date.
The Brapi plan must allow the relevant endpoints and unadjusted values. Values
are **gross estimates, not confirmed cash credits**; missing historical trades,
corporate actions and JCP taxes can make them inaccurate. FII amortizations are
not income and are excluded. `rendaMensalEst` sums stored calculated values whose
payment dates fall in the current month in São Paulo, including closed positions.
It returns zero when no records are available, even if synchronization failed or
never ran; it does not refresh providers on read. Existing US stock positions
can synchronize only the latest payment returned by the free
[SmarterDividends API](https://smarterdividends.com/dividend-api): earlier payments
in the same month may be missing. The source's ex-dividend calendar provides the
last eligible purchase date. US amounts remain in USD in storage and are converted
on summary read using the current USD/BRL bid. If unavailable, the USD portion is
zero and `avisos` contains `ConversaoMoedaIndisponivel`; BRL amounts are retained.
For a US stock operation, send `assetType: "stock_abroad"` to `POST /transactions`;
the ticker is checked through SmarterDividends and transaction prices are in USD.
Spreadsheet imports use Brapi for ticker validation.
US stock market prices are not refreshed or converted for the portfolio valuation:
new stocks have no available BRL quote and therefore contribute zero under the
current missing-price policy. This does not affect USD dividend conversion.

In the wallet summary, distribution `quantidade` is a decimal string preserving
fractional units, while `quantidadeAtivos` counts nonzero positions in the class.
Missing market prices are treated as zero without a separate indicator.

The source has no stable event ID. Events with the same type and record date for
one position, or a change in a previously stored event or its historical quantity,
cause a conflict requiring manual review; the synchronization is transactional.
The chosen start date filters by payment date, not record date. Incomplete or
unavailable Brapi data fails rather than being represented as zero.

## 📚 API Documentation

- Scalar UI: [http://localhost:8080/scalar](http://localhost:8080/scalar)
- OpenAPI JSON: [http://localhost:8080/v3/api-docs](http://localhost:8080/v3/api-docs)

The Scalar page loads its interface from jsDelivr, so the browser needs internet access to display it.

## 📡 Endpoints

### Wallet

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/wallet` | Create a wallet |
| GET | `/wallet` | List all wallets |
| GET | `/wallet/all` | List all wallets (explicit alias) |
| GET | `/wallet/{id}` | Get wallet by ID |
| PUT | `/wallet` | Rename a wallet |
| DELETE | `/wallet/{id}` | Delete a wallet |
| GET | `/wallet/infoBasica/{walletId}` | Get wallet summary and asset allocation |
| GET | `/wallet/infoBasica/{walletId}/atualizar` | Refresh prices for assets in the wallet via Brapi and return the summary |
| POST | `/wallet/{walletId}/import` | Import an Excel file using multipart field `file` |
| GET | `/wallet/{walletId}/transactions?page=0&size=20` | List wallet transactions by operation date and ID, newest first |
| POST | `/wallet/scheduler/asset-price/{acao}` | Enable or disable automatic asset price updates (`ATIVAR` or `DESATIVAR`) |

`GET /wallet/{id}` retains `id`, `name` and `assetPositions`. Each position retains
`ticker`, `assetName`, `assetType`, `quantity`, `averagePrice`, `totalCost` and adds
`currentPrice`, `marketValue`, `lastPriceUpdate`. Example (numbers are JSON numbers,
not strings):

```json
{"id":1,"name":"Principal","assetPositions":[{"ticker":"PETR4","assetName":"Petrobras","assetType":"STOCK","quantity":1.5,"averagePrice":30.00000000,"totalCost":45.00,"currentPrice":40.00000000,"marketValue":60.00,"lastPriceUpdate":"2026-11-14T10:15:30"}]}
```

`quantity`, `averagePrice`, `totalCost`, `currentPrice` and `marketValue` use
BigDecimal JSON decimal numbers (clients requiring exact precision should parse
as decimals, not binary floating point). Quantity retains its persisted fractional
scale; average and current price retain persisted scale (up to 8 decimal places
for average price and 8 for current price). `totalCost` is historical average
price times quantity, rounded HALF_UP to 2 decimals; `marketValue` is current
price times quantity, rounded HALF_UP to 2 decimals. They must not be conflated.
When the current price is missing, `currentPrice`, `marketValue` and
`lastPriceUpdate` are all JSON null, even if a stale update time exists. A
persisted zero price is different from a missing price. For a zero-quantity
position with a known price, `marketValue` is numeric 0.00; existing zero-balance
and average-price behavior is unchanged. The summary endpoint independently
treats missing prices as zero for totals and excludes zero-balance positions.
`lastPriceUpdate` is the persisted LocalDateTime serialized as ISO-8601 local
date-time, without a timezone or an invented UTC offset. An empty wallet returns
`assetPositions: []`. Existing fields and endpoints remain available.

### Transactions

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/transactions` | Register a BUY or SELL transaction |

Transaction types: `BUY`, `SELL`

`POST /transactions` manual now requires currency, asset type and date, for example:

```json
{"walletId":7,"ticker":"PETR4","type":"BUY","assetType":"stock","currency":"BRL","lastPrice":null,"quantity":10,"price":38.75,"date":"30/10/2026"}
```

The response retains `nameWallet`, `nameAsset`, `quantity`, `price` and `date`
(the **registration** date), and adds `id`, `type`, `ticker` and
`transactionDate` (the **effective operation** date, ISO `yyyy-MM-dd`). For
example, a historically dated operation registered on 2026-11-14 returns:

```json
{"nameWallet":"Principal","nameAsset":"Petrobras","quantity":10,"price":38.75,"date":"2026-11-14","id":42,"type":"BUY","ticker":"PETR4","transactionDate":"2026-10-30","currency":"BRL","originalCurrency":"BRL","originalPrice":38.75,"exchangeRate":null}
```

The manual request `date` and spreadsheet operation date are required. Manual
requests use `dd/MM/yyyy`. The request `lastPrice` does not establish a
trusted market quote: the service uses the validated provider quote, not the
client-supplied value, and accepts market valuation only with explicit BRL
provenance. Do not present this field as a reliable way to update market prices
in a client. The endpoint path and import precision remain unchanged; imports
cannot mix unknown currency into an existing known-currency balance.

### Automatic price updates

Automatic price updates are enabled when the application starts. The first update runs after five minutes, then subsequent updates run five minutes after each execution completes. All registered assets are updated through Brapi; a failure for one ticker does not stop updates for the others.

Use the scheduler endpoint to change this behavior:

```http
POST /wallet/scheduler/asset-price/ATIVAR
POST /wallet/scheduler/asset-price/DESATIVAR
```

Manual synchronization with `GET /wallet/infoBasica/{walletId}/atualizar` remains available regardless of whether automatic updates are enabled.

The schedule delay values are configurable in milliseconds:

| Property | Default |
|----------|---------|
| `wallet.assets.price-update-initial-delay` | `300000` (5 minutes) |
| `wallet.assets.price-update-delay` | `300000` (5 minutes) |

Set these as Spring environment properties (for example, `WALLET_ASSETS_PRICE_UPDATE_DELAY=60000`).

## 🧪 Running Tests

### Bounded XLS/XLSX import (R4)

`POST /wallet/{walletId}/import` accepts multipart field `file`: at most **10 MiB**
per file and **11 MiB** per request (binary units, matching the UI's nominal 10 MB
limit). The backend checks extension **and** Excel content, the first-row header,
and workbook structure. Only one sheet, 20 columns and 5,000 data rows are allowed;
the last row/column index also respects these bounds, including formatted blank
rows/cells. XLSX expansion is capped at 50 MiB, counting actual ZIP output before
opening a workbook. XLS uses POI's streaming BIFF event preflight. A bounded
temporary file is removed after parsing or rejection; no workbook is opened for
an out-of-bounds structure. POI's existing ZIP safety checks remain enabled.

Trade layout columns (zero-based): 0 `Data`/`Data do Negócio`, 1 `Tipo`/`Tipo de
Movimentação`, 5 `Ticker`/`Código de Negociação`, 6 `Quantidade`, 7 `Preço`.
Headers ignore case and accents. Empty files/sheets and invalid headers are
rejected. Numeric cells and decimal text (`25.50`, `25,50`, `1.234,56`) are
accepted; formulas anywhere in a data row reject that row **without evaluation**.
Native Excel dates and text `dd/MM/yyyy` are accepted.

The B3 `Movimentação` layout locates columns by name: `Entrada/Saída`, `Data`,
`Movimentação`, `Produto`, `Quantidade`, and `Preço unitário`. A
`Transferência - Liquidação` row uses the ticker from `Produto`, treats credit
as a buy and debit as a sell, and requires the unit price cell to show a BRL
format (`R$`). The operation total is not used as a unit price. Other events
such as interest, splits, subscriptions, CDB and Tesouro movements appear in
`ignoredRows` with source row numbers. Existing balance, date, currency and
ticker validations also apply.

An HTTP 200 import response reports actual outcomes. `totalRows` is the sum of
`successCount`, `errorCount` and `ignoredCount`. For compatibility, duplicates
are included in `errors` and `errorCount`, with `duplicateCount` identifying
that subset. Refresh `GET /wallet/{walletId}` after import to read
`assetPositions`. The history route returns `content` and `page` metadata,
requires a page size from 1 to 100, and returns 404 for a missing wallet.

At most two uploads are active per application instance. Groups run on four
workers with a queue of 100. Within each ticker, rows are applied from oldest to
newest, with source row number breaking ties.
Saturation before any group is accepted returns **503** with no financial work
submitted for that upload. Rejected groups after processing starts become
per-row errors; the request waits for accepted groups and reports actual partial
results. Multipart size rejection is **413**; invalid workbook/content is **400**.
There is no global import timeout or claim that disconnects/timeouts undo commits.
Deployments with multiple instances must enforce any cluster-wide quotas separately.

For requests rejected from their declared Content-Length before the body is
consumed, the servlet container's bounded discard policy may close the connection
before the client receives a 413. Clients must also handle transport errors; the
backend does not disable that safety to drain unbounded oversized bodies.

Brapi and AwesomeAPI have explicit 3-second connection and 10-second read
timeouts per HTTP call. Successful ticker validation is reused only within the
current upload; failures are not cached. C4 remains unchanged: at most two
attempts per row per upload, duplicates without retry, individual operation
commits, and persisted idempotency identities preventing repeated financial writes.
Legacy rows with null import identity remain outside automatic deduplication.

R4 tests: `mvn -Dtest=ImportResourceLimitsTest,ImportExecutorConfigurationTest,ImportUploadLimitsTest,BrapiTimeoutTest,AwesomeApiTimeoutTest test`.
The HTTP multipart tests start only an isolated random-port server with mocked
persistence and no datasource. Provider timeout tests use localhost only.
`ImportResourcePostgresTest` uses a synthetic workbook, real commits and a mocked
provider; it requires the guarded disposable PostgreSQL environment described
above (no personal XLSX). Run it with `mvn -Dtest=ImportResourcePostgresTest test`.
JaCoCo (Java 25 compatible) produces `target/site/jacoco/{index.html,jacoco.xml}`
with `mvn verify`; skipped PostgreSQL tests do **not** establish persistence gates.

```bash
./mvnw test
```

## 🗄️ Database Config

| Property | Value |
|----------|-------|
| Host | `localhost:5433` |
| Database | `wallet` |
| Username | `proposaldb` |
| Password | `docker` |
