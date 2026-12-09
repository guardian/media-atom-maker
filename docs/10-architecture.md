# Architecture

## Graph

```mermaid
graph LR
    Pluto((Pluto)):::External
    YouTube((YouTube)):::External
    CAPI((CAPI)):::External
    Composer((Composer))
    uploads-to-pluto{{uploads-to-pluto<br/>Kinesis}}:::Stream
    media-atom-maker-ingested-videos{{media-atom-maker-ingested-videos<br/>SQS}}:::Stream
    PlutoIntegrationIncomingStream{{PlutoIntegrationIncomingStream<br/>Kinesis}}:::Stream
    uploads-to-pluto --> Pluto
    Pluto --> media-atom-maker-ingested-videos
    Pluto --> PlutoIntegrationIncomingStream
    SendToPluto[SendToPluto<br/>lambda] --> uploads-to-pluto
    media-atom-maker-ingested-videos -->|Akka Actor| MediaAtomMaker{Media Atom Maker<br/>Scala Play<br/>EC2}
    PlutoIntegrationIncomingStream --> PlutoMessage[Pluto Message<br/>Ingestion<br/>Lambda]
    PlutoMessage --> MediaAtomMaker
    MediaAtomMaker <--> PlutoCommissions[(Pluto<br/>Commissions<br/>dynamo<br/>table)]
    MediaAtomMaker <--> PlutoProjects[(Pluto<br/>Projects<br/>dynamo<br/>table)]
    MediaAtomMaker <--> MediaAtomMakerProd[(MediaAtom<br/>Maker<br/>dynamo<br/>table)]
    MediaAtomMaker <--> PublishedMedia[(PublishedMedia<br/>AtomMaker<br/>dynamo<br/>table)]
    MediaAtomMaker --> MediaAtomMakerUpload[[Media Atom<br/>Maker Upload<br/>S3 bucket]]
    MediaAtomMaker --> uploads-to-pluto
    User(((User)))
    User --> ClientSide
    User --> Pluto
    ClientSide[Client Side UI<br/>React<br/>]
    ClientSide --> MediaAtomMaker
    ClientSide --> MediaAtomMakerUpload
    ClientSide -->|API| Composer
    MediaAtomMakerUpload --> Uploader
    Uploader[Uploader<br/>Step Function]
    Uploader --> SendToPluto
    Uploader --> YouTube
    Uploader --> UploadsOrigin[[uploads-<br/>origin.guim.co.uk<br/>S3 bucket]]
    UploadsOrigin --> CAPI
    MediaAtomMaker --> PublishAtom[Publish Atom<br/>SNS Topic]
    Scheduler[Scheduler lambda<br/>Every 15 minutes]
    Scheduler --> MediaAtomMaker
    CAPI --> Scheduler
    CAPI --> LaunchDetector[LaunchDetector<br/>EC2 Instance <br/>Watches for atom changes]
    LaunchDetector -->|HTTP requests| Pluto
    PublishAtom --> CAPI
    Expirer[Expirer lambda<br/>Every 15 minutes]
    CAPI --> Expirer
    Expirer --> YouTube
    subgraph workflow
      Workflow((Workflow backend))
      WorkflowFrontend((workflow-frontend))
    end
    ClientSide -->|Lookup and edit workflow details for atoms| Workflow
    User --> WorkflowFrontend
    WorkflowFrontend -->|Create atom requests| MediaAtomMaker
    classDef External padding: 50px, width: 200px, font-size: 25px
    classDef Stream stroke-dasharray: 5 5
```

## Design

Media Atom Maker (MAM) is architected as a collection of resources, primarily a Scala Play App with a React frontend
that facilitates the management and publishing of video content, typically hosted in YouTube. This system is built using
various AWS services, including S3 buckets, Lambdas, Step Functions, and DynamoDB for content state management. It
integrates with Composer, YouTube, the Content API (CAPI), and Pluto for content its publishing workflows.

### EC2 Backend

The main backend of MAM is a Scala Play App running on EC2 serving the client side and providing an API to manage media
atoms and other metadata. It manages the content state using DynamoDB tables.

### Client Side

The client side is a React app bundled using Vite and served via the Play app. The project uses Redux for state
management.

### Uploader

The backend grants browser credentials for direct upload of media content to an S3 bucket. Objects are then picked up by
the Uploader step function and processed. These assets are either sent to YouTube or processed and added to the
`uploads.guim.co.uk` S3 bucket.

[Uploader Step Function README](../uploader/README.md)

### Cloudformation Stacks

The application has several cloudformation stacks:

- media-atom-maker-{Stage} – Primary resources stack
- media-atom-maker-{Stage}-dynamo – DynamoDB tables (AtomMaker, PublishedAtomMaker and ManualPlutoAtomMaker)
- media-atom-pipeline-{Stage} – Uploader step function resources
- media-atom-maker-DEV – Resource for integration with local testing (different template to the primary stack)

## Integrations

### Machine-created drafts

`POST /api/atoms` accepts the same HMAC authentication as the Pluto ingestion
endpoints. Without HMAC headers it retains Pan-Domain browser authentication,
including Guardian email domain, MFA, basic-access permission and CSRF checks.
Cookie-free machine requests do not need a browser session or CSRF token.

Send a JSON `MediaAtomBeforeCreation` body with `Content-Type: application/json`.
Sign the UTC HTTP date, a newline and the URL pathname (`/api/atoms`) with
HMAC-SHA256 using an accepted shared secret, then Base64-encode the signature.
Supply `X-Gu-Tools-HMAC-Date`, `X-Gu-Tools-HMAC-Token: HMAC <signature>` and a
descriptive `X-Gu-Tools-Service-Name` audit label. The existing
[Pluto request helper](../pluto-message-ingestion/src/hmac-request.ts) illustrates
the signing protocol.

Successful creation returns `201 Created`, the complete MediaAtom JSON with a
generated UUID in top-level `id`, and `Location: /atom/<id>`. The Location contract
is unchanged; the editor UI is at `/videos/<id>`. An unscheduled metadata-only
request creates revision 1 with no published change record, assets, active
version or duration. It saves to the preview store and publishes a preview update,
not a live publication, upload or YouTube operation.

To associate an existing Iconik hierarchy and placeholder asset at creation,
include the optional top-level `iconikData` object:

```json
{
  "title": "Example draft",
  "category": "News",
  "contentChangeDetails": { "revision": 0 },
  "keywords": [],
  "blockAds": false,
  "tags": [],
  "byline": [],
  "commissioningDesks": [],
  "atomTagIds": [],
  "iconikData": {
    "workingGroupId": "<working-group-id>",
    "commissionId": "<commission-id>",
    "projectId": "<project-id>",
    "masterPlaceholderId": "<placeholder-asset-id>"
  }
}
```

All four Iconik fields are optional. Supply the existing IDs, not display names;
they are persisted without validating or deriving the hierarchy. The Iconik tab
looks up Working Group, Commission and Project names from MAM's ingested Iconik
records, so those records must be available for their names to display. When
`masterPlaceholderId` is present, the tab also offers **Open asset in Iconik**,
linking to `https://app.iconik.io/asset/<placeholder-asset-id>` independently of
the existing project link. This is an Iconik asset ID, not an atom ID or project
collection ID.

Creation only stores these associations and emits the preview update; it does
not send an Iconik project-assignment notification or create a placeholder asset.
Omitting `iconikData` preserves the existing creation behaviour.

Access is granted to holders of any secret accepted by the configured HMAC
verifier; this is **not a create-only credential**. The service-name header is
caller-supplied attribution, not a verified service identity or permission
boundary. Multiple accepted keys support rotation, not endpoint-specific access.

Creation is **not idempotent**: every request generates a new UUID. Persistence
precedes preview event publication, so publication failure can return an error
after saving an Atom. A timeout can also leave the result uncertain. Automatic
retries may create duplicates; event-driven clients need an idempotency or
reconciliation strategy.

A future Lambda needs a stage-matched MAM hostname and accepted secret, Secrets
Manager IAM/KMS permissions, and network access to MAM and Secrets Manager.
This endpoint change does not provision those prerequisites.

### Pluto

Pluto is the Guardian's media asset management system, confusingly also referred to as MAM. Its taxonomy consists of
Commissions, Projects and Deliverables. It provides a way to manage media assets, and expects users to have access to
the shared asset drive.

Media Atom Maker and Pluto communicate via Kinesis and SQS to transmit updates and metadata between each system.

Commissions and Projects are ingested via the Pluto Message Ingestion Kinesis stream and stored in DynamoDB. These can
then be applied to media atoms to provide navigation between content and their assets.

Media Atom Maker events are sent to Pluto via the Upload To Pluto Kinesis stream. These include notifications of when
videos are uploaded, and when Pluto projects are assigned to atoms.

There is also an EC2 [LaunchDetector service](https://github.com/guardian/multimedia-launchdetector-v3) which watches CAPI's firehose stream for atom changes and makes HTTP
requests to Pluto services.

[Pluto Message Ingestion](../pluto-message-ingestion/README.md)

### CAPI

Media atoms are published via CAPI using the Publish Atom SNS topic.

The Expirer lambda periodically checks the state of media atoms in CAPI and if they are expired updates their status in
YouTube to private.

The Scheduler lambda periodically checks the state of media atoms in preview CAPI and if they are scheduled for launch sends a
request to the media atom maker backend API to publish them.

### YouTube

YouTube is the main host for Guardian media content. Media Atom Maker communicates with YouTube via its APIs.

[Documentation](08-youtube.md)

### Composer

Composer is the Guardian's digital CMS. Media Atom Maker makes calls to the Composer API in order to create content
pages for media atoms.

It also allows videos to be embedded into Composer content using an iFrame interface of the MAM UI to choose the right
atom.

[Documentation](09-composer-integration.md)

### Workflow

[Workflow](https://github.com/guardian/workflow/) is a Guardian tool, used for tracking content in production. Media Atom Maker can display the Workflow state for any atom tracked in Workflow, and offers users the ability to edit it.

On loading the Workflow tab in the UI for the first time, media atom maker queries Workflow for the sections, priorities, and statuses it should display as form options, as well as looking up the atom’s current state in Workflow.

```mermaid
---
title: Workflow queries (first navigation)
---
sequenceDiagram
  actor User
  participant MAMFrontend
  User ->> MAMFrontend: Navigate to an atom’s Workflow tab
  par Get atom info
      MAMFrontend -) Workflow: GET /api/atom/<ID>
      Workflow --) MAMFrontend: atom info
      MAMFrontend -->> User: Display Workflow details
  and Get workflow sections
      MAMFrontend -) Workflow: GET /api/sections
      Workflow --) MAMFrontend: sections
      MAMFrontend -) MAMFrontend: add sections to drop-down candidates
  and Get workflow statuses
      MAMFrontend -) Workflow: GET /api/statuses
      Workflow --) MAMFrontend: statuses
      MAMFrontend -) MAMFrontend: add statuses to drop-down candidates
  and Get workflow priorities
      MAMFrontend -) Workflow: GET /api/priorities
      Workflow --) MAMFrontend: priorities
      MAMFrontend -) MAMFrontend: add priorities to drop-down candidates
  end
```

On subsequent navigations (within the same session), only the request for the atom state is repeated:

```mermaid
---
title: Workflow queries (subsequent navigations)
---
sequenceDiagram
  actor User
  participant MAMFrontend
  User ->> MAMFrontend: Navigate to an atom’s Workflow tab
  MAMFrontend -) Workflow: GET /api/atom/<ID>
  Workflow --) MAMFrontend: atom info
  MAMFrontend -->> User: Display Workflow details
```

#### Creating atoms from Workflow

There is also [an endpoint `/api/workflow/atoms`](https://github.com/guardian/media-atom-maker/blob/6af274c02be19c860c89f6e46556d26ca88df058/conf/routes#L30) that [workflow-frontend uses to create media atoms](https://github.com/guardian/workflow-frontend/blob/12c278df845785667ae4e13e8438a2fe6a8dd263/public/lib/media-atom-maker-service.js#L10-L17) from within workflow.

(When I test this in CODE [the request made by the frontend fails with a 403](https://github.com/guardian/workflow-frontend/issues/536), so I don’t know if this functionality is currently working.)

```mermaid
---
title: Creating atoms from Workflow
---
sequenceDiagram
  actor User
  participant WorkflowFrontend
  participant MediaAtomMaker
  User ->> WorkflowFrontend: Create new media atom
  WorkflowFrontend ->> MediaAtomMaker: POST /api/workflow/atoms
  MediaAtomMaker -->> WorkflowFrontend: 201 Created (New atom details, Location header)
```
