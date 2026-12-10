export type WebhookRoute =
  | { kind: 'forward'; path: string }
  | { kind: 'discard'; reason: string };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function payloadData(payload: unknown): Record<string, unknown> | undefined {
  return isRecord(payload) && isRecord(payload.data) ? payload.data : undefined;
}

function validId(id: unknown) {
  return typeof id === 'string' && /^[0-9a-f-]+$/i.test(id) ? id : undefined;
}

function validAssetId(data: Record<string, unknown> | undefined) {
  return validId(data?.asset_id);
}

function assetRoute(payload: unknown, endpoint: string): WebhookRoute {
  const assetId = validAssetId(payloadData(payload));
  if (!assetId) {
    return { kind: 'discard', reason: 'missing or invalid data.asset_id' };
  }
  return { kind: 'forward', path: `/api/iconik/assets/${assetId}/${endpoint}` };
}

// Publish and metadata webhooks may only identify the asset by the top-level
// object_id
function assetOrObjectRoute(payload: unknown, endpoint: string): WebhookRoute {
  const assetId =
    validAssetId(payloadData(payload)) ??
    (isRecord(payload) ? validId(payload.object_id) : undefined);
  if (!assetId) {
    return {
      kind: 'discard',
      reason: 'missing or invalid data.asset_id or object_id'
    };
  }
  return { kind: 'forward', path: `/api/iconik/assets/${assetId}/${endpoint}` };
}

// Only CLOSED files have finished uploading to Iconik storage
function fileUploadRoute(payload: unknown): WebhookRoute {
  const data = payloadData(payload);
  const assetId = validAssetId(data);
  if (!assetId) {
    return { kind: 'discard', reason: 'missing or invalid data.asset_id' };
  }
  if (data?.status !== 'CLOSED') {
    return { kind: 'discard', reason: 'file is not CLOSED' };
  }
  return { kind: 'forward', path: `/api/iconik/assets/${assetId}/upload` };
}

// Messages without a webhookType predate routing and came from the test webhook
export function routeWebhook(
  webhookType: string | undefined,
  payload: unknown
): WebhookRoute {
  switch (webhookType ?? 'test') {
    case 'test':
      return { kind: 'forward', path: '/api/iconik/webhook' };
    case 'asset/create':
      return assetRoute(payload, 'atom');
    case 'asset/publish':
      return assetOrObjectRoute(payload, 'publications');
    case 'asset/update':
      return assetOrObjectRoute(payload, 'metadata');
    case 'file/update':
      return fileUploadRoute(payload);
    default:
      return { kind: 'discard', reason: 'unknown webhookType' };
  }
}
