import { createHmac } from 'node:crypto';

export function postWebhook(
  url: string,
  body: string,
  secret: string
): Promise<Response> {
  const date = new Date().toUTCString();
  const pathname = new URL(url).pathname;
  const token = createHmac('sha256', secret)
    .update(`${date}\n${pathname}`, 'utf8')
    .digest('base64');

  return fetch(url, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Gu-Tools-HMAC-Date': date,
      'X-Gu-Tools-HMAC-Token': `HMAC ${token}`,
      'X-Gu-Tools-Service-Name': 'iconik-webhook-ingestion'
    },
    body,
    redirect: 'error',
    signal: AbortSignal.timeout(10_000)
  });
}
