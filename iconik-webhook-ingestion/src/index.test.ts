import type { SQSEvent, SQSRecord } from 'aws-lambda';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { handler } from './index';

function record(messageId: string): SQSRecord {
  return {
    messageId,
    receiptHandle: 'receipt',
    body: '{"example":"webhook"}',
    attributes: {
      ApproximateReceiveCount: '1',
      SentTimestamp: '0',
      SenderId: 'sender',
      ApproximateFirstReceiveTimestamp: '0'
    },
    messageAttributes: {},
    md5OfBody: 'checksum',
    eventSource: 'aws:sqs',
    eventSourceARN: 'arn:aws:sqs:eu-west-1:123456789012:queue',
    awsRegion: 'eu-west-1'
  };
}

describe('handler', () => {
  afterEach(() => vi.restoreAllMocks());

  it('logs each received record and acknowledges the batch', async () => {
    const log = vi.spyOn(console, 'log').mockImplementation(() => undefined);
    const event: SQSEvent = { Records: [record('first'), record('second')] };

    await expect(handler(event)).resolves.toEqual({ batchItemFailures: [] });
    expect(log).toHaveBeenCalledTimes(2);
    expect(log).toHaveBeenNthCalledWith(
      1,
      JSON.stringify({
        message: 'Received Iconik webhook',
        sqsMessageId: 'first'
      })
    );
    expect(log).toHaveBeenNthCalledWith(
      2,
      JSON.stringify({
        message: 'Received Iconik webhook',
        sqsMessageId: 'second'
      })
    );
  });
});
