import type { SQSRecord } from 'aws-lambda';
import { postWebhook } from './hmac-request';
import { routeWebhook } from './route-webhook';

export async function processRecord(
  record: SQSRecord,
  baseUrl: string,
  secret: string
): Promise<void> {
  const webhookType = record.messageAttributes.webhookType?.stringValue;

  let payload: unknown;
  try {
    payload = JSON.parse(record.body);
  } catch (error) {
    if (!(error instanceof SyntaxError)) {
      throw error;
    }
    console.error(
      JSON.stringify({
        message: 'Discarding webhook with invalid JSON',
        sqsMessageId: record.messageId,
        webhookType
      })
    );
    return;
  }

  const route = routeWebhook(webhookType, payload);
  if (route.kind === 'discard') {
    console.error(
      JSON.stringify({
        message: `Discarding webhook: ${route.reason}`,
        sqsMessageId: record.messageId,
        webhookType
      })
    );
    return;
  }
  if (route.kind === 'log') {
    console.log(
      JSON.stringify({
        message: route.message,
        sqsMessageId: record.messageId,
        webhookType,
        payload
      })
    );
    return;
  }

  const response = await postWebhook(
    `${baseUrl}${route.path}`,
    record.body,
    secret
  );
  if (!response.ok) {
    throw new Error(`MAM returned HTTP ${response.status}`);
  }
  console.log(
    JSON.stringify({
      message: 'Forwarded Iconik webhook',
      sqsMessageId: record.messageId,
      webhookType,
      path: route.path
    })
  );
}
