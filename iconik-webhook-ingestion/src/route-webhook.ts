export type WebhookRoute =
  | { kind: 'forward'; path: string }
  | { kind: 'log'; message: string }
  | { kind: 'discard'; reason: string };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function assetAtomRoute(payload: unknown): WebhookRoute {
  const assetId =
    isRecord(payload) && isRecord(payload.data)
      ? payload.data.asset_id
      : undefined;
  if (typeof assetId !== 'string' || !/^[0-9a-f-]+$/i.test(assetId)) {
    return { kind: 'discard', reason: 'missing or invalid data.asset_id' };
  }
  return { kind: 'forward', path: `/api/iconik/assets/${assetId}/atom` };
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
      return assetAtomRoute(payload);
    case 'asset/publish':
      return { kind: 'log', message: 'Received Iconik asset publish webhook' };
    // Sent to the logging endpoint until MAM can upload files from these events
    case 'file/update':
      return { kind: 'forward', path: '/api/iconik/webhook' };
    default:
      return { kind: 'discard', reason: 'unknown webhookType' };
  }
}
