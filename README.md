
# Decks of KeyForge and SAS Tickets

## DoK Change request guidelines

#### Submit bugs or request changes to the Decks of KeyForge website. See below to suggest changes to the SAS system or card ratings

* Search [bugs](https://github.com/CorayThan/decks-of-keyforge/labels/dok-bug) or [features](https://github.com/CorayThan/decks-of-keyforge/issues?q=label%3Adok-feature+) to make sure it hasn't already been reported before creating a ticket.

[Propose a new DoK Feature](https://github.com/CorayThan/decks-of-keyforge/issues/new?assignees=CorayThan&labels=dok-feature&template=dok-feature-request.md&title=)

[Submit a bug with DoK](https://github.com/CorayThan/decks-of-keyforge/issues/new?assignees=CorayThan&labels=dok-bug&template=report-a-bug-with-dok.md&title=)

## SAS Change request guidelines

1. **Do No Harm** It is more important to prevent falsely overrated decks and cards than to accurately capture all value. Your idea should improve scores for almost all decks it touches, and very rarely cause a card to be overrated in value in decks.
2. **Legacy Cards are lower priority** If a card has not been included in the last two sets, it is considered a "legacy" card in terms of changes to SAS. Changes to legacy cards will only be considered if it is obviously inconsistent with other cards with similar scores, or there is an egregious problem.
3. **Avoid suggesting minor tweaks to scores** Make sure your change request is relevant. If you think a card is only off by 0.25 AERC most of the time, it probably isn't worth updating.
4. **Read the [About Page](https://decksofkeyforge.com/about/sas)** This page details the basic details of how decks and cards are scored in SAS.
5. **Read the AERC Rating guidelines** Find the relevant sections in the [AERC rating guidelines](
   https://docs.google.com/document/d/1WkphfSzWj-hZ8l7BMhAgNF6-8b3Qj9cFiV7gGkR9HBU/edit?usp=sharing) This google doc contains detailed information about how cards are rated, and what expectations and rules are used to maintain consistency.
6. **Compare with existing cards** using the [card search tool](https://decksofkeyforge.com/cards) to ensure your change request is consistent with existing cards.
7. **Don't make duplicates** Search the [card change issues](https://github.com/CorayThan/decks-of-keyforge/issues?q=label%3Asas-change-for-card+) or [sas feature change issues](https://github.com/CorayThan/decks-of-keyforge/issues?q=label%3Asas-feature+) to make sure your request isn't a duplicate or hasn't already been rejected

[Propose an update to a card](https://github.com/CorayThan/decks-of-keyforge/issues/new?assignees=CorayThan&labels=sas-change-for-card&template=aerc-change-request-for-card.md&title=%5BCard+Name%5D+%E2%80%93+%5BChange+Description%5D)

[Propose a new SAS Feature](https://github.com/CorayThan/decks-of-keyforge/issues/new?assignees=CorayThan&labels=sas-feature&template=sas-feature-request.md&title=)

# Setting up a DoK Dev Environment

## Install Tools

### Install Postgres & Postgres tool of choice.

DoK runs on version 13. Higher is probably fine. For working with Postgres I use a combination of my IDE's built in 
tools, PGAdmin and the command line.

### Install Java

DoK uses amazon corretto version 17. I'd recommend installing that version specifically.

https://docs.aws.amazon.com/corretto/latest/corretto-17-ug/what-is-corretto-17.html

### Install an IDE, for example Intellij or VSCode

I use Intellij as that's what I'm accustomed to and it works with Kotlin as well as TypeScript. If you don't install
Intellij you'll also need to install Kotlin.

### Install additional tools, NPM, Git etc.

## Download & Install Codebase & Data

### Clone the git repository.

`git clone https://github.com/CorayThan/decks-of-keyforge.git decks-of-keyforge`

### Setup the Dev Database

DoK needs a working database to run. However, you can download a working copy of the database from 
Amazon S3. First download the database dump: 

https://dok-db-dumps.s3.us-west-2.amazonaws.com/dok-db.dump

Then make a folder at: `/decks-of-keyforge/scripts/local-db-dump` and put the dump file there.

Then run the following commands from the project directory: 

```
createdb -h localhost -U postgres -W keyswap
pg_restore -h localhost -U postgres --clean --if-exists --no-tablespaces --no-privileges --no-owner -d keyswap ./scripts/local-db-dump/dok-db.dump
```

### Create a local secrets file

The server reads its secrets from environment variables and will not start until the required ones are set. For local
development, create a `.env.local` file in the project root (`/decks-of-keyforge/.env.local`). Spring loads it from the
working directory when you run `./gradlew bootRun`, or an IntelliJ run configuration whose working directory is the
project root. It is Git-ignored and excluded from the Docker build context, and real environment variables take
precedence over it.

```properties
# Generate each with: openssl rand -base64 32
JWT_SECRET=<random value>
API_KEY_HMAC_SECRET=<random value>

# Third-party credentials. Placeholder values let the server start; the related features won't work locally.
SECRET_API_KEY=fake
AWS_ACCESS_KEY=fake
AWS_SECRET_KEY=fake
PATREON_SECRET=fake
PATREON_CLIENT_ID=fake

# Optional. Only needed to send email.
SPRING_MAIL_PASSWORD=
```

`JWT_SECRET` must be at least 32 bytes, and `API_KEY_HMAC_SECRET` must be base64 that decodes to at least 32 bytes. Use
random local values, never production secrets, and never put secrets in a YAML file under `src/main/resources`; those
files are packaged into the jar.

Certain features will not work when you develop locally, for example emails, patreon refreshing, and uploading deck 
verification pictures.

# Developing in the DoK Codebase

## Running the project

One time run:



Before you run the first time, and after you make changes to kotlin classes annotated with `@GenerateTs` you need to
run:

```
./gradlew genSrc
```

To run the backend server run:

```
./gradlew bootRun
```

Install the dependencies for the frontend with:

```
cd ui
npm install
```

To run the frontend run:

```
cd ui
npm run start
```

When you try to login locally, remember that all passwords for all users will be 'password'.

## Setup Complete!

The above should be all you need to get started to code and test a simple change to the Decks of KeyForge codebase.

# Maintenance

## Public API key reset

Flyway migration `V188` permanently revokes all existing DoK public API keys by dropping the plaintext column. Stop old application instances before applying it; they cannot use the new schema. After deployment, users must generate a new key on the Sellers and Devs page and update their integrations. The `Api-Key` header is unchanged, but keys are opaque strings, not UUIDs. New keys are shown only at generation and stored as HMAC-SHA-256 hashes keyed with a server secret.

## Production secrets

In production, set the secrets listed above as Elastic Beanstalk environment properties sourced from AWS Secrets Manager. Store each as a
plaintext secret, not a key/value JSON secret. The EB instance profile needs `secretsmanager:GetSecretValue` on each
secret, plus `kms:Decrypt` if it uses a customer-managed KMS key. Elastic Beanstalk reads secrets only when instances
bootstrap, so restart the app server or update the environment after changing one.

Changing `JWT_SECRET` logs out every user. Changing `API_KEY_HMAC_SECRET` invalidates every issued public API key, so
treat it as permanent and back it up; losing it has the same effect.

## Monthly data export

Starting at midnight Pacific on the 1st of each month, the app writes a zip of every deck (with its
`deck_sas_values_searchable` values), every card, and a `manifest.json`. It uploads the zip to a private S3 bucket. The check
repeats every 6 hours until that month's export succeeds, and it only runs in the `prod` env. Each
`SUPPORT_SOPHISTICATION`+ patron can generate one 15 minute download link per export on the Sellers and Devs page. The
two most recent exports are kept, and older ones are deleted. If an archive uploads but its database record fails to
save, the archive is deleted right away. Each 6-hour check also deletes any archive under `exports/` that has no
database record and is more than a day old, e.g. if the app stopped between the upload and the save.

One-time AWS setup:

1. Create a private bucket in `us-west-2` named `dok-data-exports` with Block Public Access on. To use a different
   name, set the `DATA_EXPORT_BUCKET` environment property.
2. Give the IAM user for `AWS_ACCESS_KEY` `s3:PutObject`, `s3:GetObject`, `s3:DeleteObject`, and
   `s3:AbortMultipartUpload` on `arn:aws:s3:::dok-data-exports/*`, plus `s3:ListBucket` on
   `arn:aws:s3:::dok-data-exports` (used to find orphaned archives). Download links are signed with this user's keys,
   so it needs `s3:GetObject`. `AmazonS3FullAccess` also covers all of these.
3. Add a lifecycle rule that deletes incomplete multipart uploads after 1 day, so failed uploads don't keep billing.

The export is written to `/var/tmp` before uploading (the system temp dir is used if `/var/tmp` doesn't exist). On
Amazon Linux 2023 `/tmp` is stored in RAM, while `/var/tmp` is on the instance's disk. The app server needs at least
2 GB free there (or 125% of the previous export's size, if larger); check with `df -h /var/tmp`. If there isn't
enough space, the export logs an error and retries on the next 6-hour check. While writing, it also stops and deletes
the partial file if free space drops below 1 GB, so it can't fill the disk. Either case emails coraythan@gmail.com,
at most once a day.

## Deploy new version:

Ensure you've revved the version in `build.gradle.kts` then run:

```
./scripts/build-and-push.ps1
```

Login to AWS Elastic Beanstalk. Go to Upload and deploy. For file choose:

```
/docker/Dockerrun.aws.json
```

## Make reduced size card images
*Would be nice to automate this so the service uploads newly found card images to S3.*

Delete `*.png` in `/card-imgs/`. Uncomment line in RunOnStart. Run app. In `/card-imgs/` run:

```powershell
.\pngquant.exe --ext=.png --force 256 *.png
```

upload to S3 public with headers: `Cache-Control: max-age=31536000`

# Notes Section
*The remainder of this readme are notes I've taken over time about how to manage the project. These may be confusing 
and/or out of date.*

making the db in RDS:

RDS create database

postgres

only enable free tier

20GB

name: keyswap-{env}

master username: coraythan

publicly accessible yes

choose default VPC-security group

db name: keyswap

3 day backups

connecting with pgadmin

maintenance db keyswap
coraythan

## Export deck data to CSV
*This is out of date. It needs to be revised and then run again.*

```
cd 'C:\Program Files\PostgreSQL\12\scripts\'
.\runpsql.bat
// server click enter
// database enter: keyswap
SET CLIENT_ENCODING TO 'utf8';

\COPY (select keyforge_id, name, expansion, house_names_string, sas_rating, synergy_rating, antisynergy_rating, aerc_score, amber_control, expected_amber, artifact_control, creature_control, efficiency, recursion, disruption, creature_protection, other, effective_power, raw_amber, action_count, upgrade_count, creature_count, power_level, chains, wins, losses, card_names from deck) to 'C:\Users\Coray\Downloads\dok-decks.csv' DELIMITER ',' CSV HEADER;
```

Find it in downloads 

## Kill long queries
*This is a useful postgresql query that will kill long running queries if DoK has deck searches going that will never 
end.*
```postgresql
SELECT pg_cancel_backend(pg_stat_activity.pid)
from pg_stat_activity

WHERE (now() - pg_stat_activity.query_start) > interval '5 minutes' and state = 'active';

SELECT
  pid,
  now() - pg_stat_activity.query_start AS duration,
  query,
  state
FROM pg_stat_activity
WHERE (now() - pg_stat_activity.query_start) > interval '5 minutes' 
LIMIT 10;
```

## Refresh Primary Patreon account

Go to profile for coraythan

Unlink and relink with buttons.

## Make patreon request with postman

Go to: https://www.patreon.com/portal/registration/register-clients

Copy Creator's Access Token into the auth header

To update passwords run: 
```postgresql
UPDATE key_user
SET password = '$2a$10$N3UlNyYNgndwUQgYos1hq.jwIL.K4utk14pYtZki2Otc3Ii7WdvuW';
```
The password for all users will be "password".
