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

// Messages without a webhookType predate routing and came from the test webhook
export function routeWebhook(
  webhookType: string | undefined,
  payload: unknown
): WebhookRoute {
  switch (webhookType ?? 'test') {
    case 'test':
      return { kind: 'forward', path: '/api/iconik/webhook' };
    case 'asset/create':
    case 'file/update':
      return {
        kind: 'discard',
        reason: `${webhookType} forwarding is disabled`
      };
    case 'asset/publish':
      return assetOrObjectRoute(payload, 'publications');
    case 'asset/update':
      return assetOrObjectRoute(payload, 'metadata');
    default:
      return { kind: 'discard', reason: 'unknown webhookType' };
  }
}
