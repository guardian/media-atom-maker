import { createHmac } from 'node:crypto';
import type { SQSRecord } from 'aws-lambda';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { readSecretValue } from './secrets-manager';
import { handler } from './index';

vi.mock('./secrets-manager');

function record(
  messageId: string,
  body = '{"example":"webhook"}',
  webhookType?: string
): SQSRecord {
  return {
    messageId,
    receiptHandle: 'receipt',
    body,
    attributes: {
      ApproximateReceiveCount: '1',
      SentTimestamp: '0',
      SenderId: 'sender',
      ApproximateFirstReceiveTimestamp: '0'
    },
    messageAttributes: webhookType
      ? { webhookType: { dataType: 'String', stringValue: webhookType } }
      : {},
    md5OfBody: 'checksum',
    eventSource: 'aws:sqs',
    eventSourceARN: 'arn:aws:sqs:eu-west-1:123456789012:queue',
    awsRegion: 'eu-west-1'
  };
}

describe('handler', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const readSecretMock = vi.mocked(readSecretValue);

  beforeEach(() => {
    vi.stubEnv('STAGE', 'CODE');
    vi.stubGlobal('fetch', fetchMock);
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-07T15:00:00Z'));
    vi.spyOn(console, 'log').mockImplementation(() => undefined);
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    fetchMock.mockReset();
    readSecretMock.mockReset();
    readSecretMock.mockImplementation(name =>
      Promise.resolve(
        name.endsWith('/hostname') ? 'mam.example' : 'test-secret'
      )
    );
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('routes asset publish webhooks to atom and file with separately signed requests', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));
    const body = JSON.stringify({
      event_type: 'assets',
      object_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
      operation: 'publish',
      data: { asset_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4' }
    });

    await expect(
      handler({ Records: [record('publish', body, 'asset/publish')] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(readSecretMock).toHaveBeenCalledWith(
      'media-service/CODE/media-atom-maker/hostname'
    );
    expect(readSecretMock).toHaveBeenCalledWith(
      'media-service/CODE/media-atom-maker/hmac-secret'
    );
    expect(fetchMock).toHaveBeenCalledTimes(2);
    for (const [index, endpoint] of ['atom', 'file'].entries()) {
      const path = `/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/${endpoint}`;
      const token = createHmac('sha256', 'test-secret')
        .update(`Mon, 07 Dec 2026 15:00:00 GMT\n${path}`)
        .digest('base64');
      expect(fetchMock).toHaveBeenNthCalledWith(
        index + 1,
        `https://mam.example${path}`,
        expect.objectContaining({
          method: 'PUT',
          body,
          redirect: 'error',
          headers: {
            'Content-Type': 'application/json',
            'X-Gu-Tools-HMAC-Date': 'Mon, 07 Dec 2026 15:00:00 GMT',
            'X-Gu-Tools-HMAC-Token': `HMAC ${token}`,
            'X-Gu-Tools-Service-Name': 'iconik-webhook-ingestion'
          }
        })
      );
    }
  });

  it('routes publish webhooks without data.asset_id using object_id', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));
    const body = JSON.stringify({
      event_type: 'assets',
      object_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
      operation: 'publish',
      data: {}
    });

    await expect(
      handler({ Records: [record('publish', body, 'asset/publish')] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    for (const endpoint of ['atom', 'file']) {
      expect(fetchMock).toHaveBeenCalledWith(
        `https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/${endpoint}`,
        expect.objectContaining({ method: 'PUT', body })
      );
    }
  });

  it.each([0, 1])(
    'retries a publish message when destination %i fails',
    async failedIndex => {
      fetchMock.mockResolvedValueOnce(
        new Response(null, { status: failedIndex === 0 ? 503 : 200 })
      );
      if (failedIndex === 1) {
        fetchMock.mockResolvedValueOnce(new Response(null, { status: 503 }));
      }
      const body = '{"object_id":"31e32478"}';

      await expect(
        handler({ Records: [record('publish', body, 'asset/publish')] })
      ).resolves.toEqual({
        batchItemFailures: [{ itemIdentifier: 'publish' }]
      });
      expect(fetchMock).toHaveBeenCalledTimes(failedIndex + 1);
    }
  );

  it('retries the publish message when the file endpoint cannot find the atom', async () => {
    fetchMock
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockResolvedValueOnce(new Response(null, { status: 404 }));

    await expect(
      handler({
        Records: [
          record('publish', '{"object_id":"31e32478"}', 'asset/publish')
        ]
      })
    ).resolves.toEqual({
      batchItemFailures: [{ itemIdentifier: 'publish' }]
    });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      'https://mam.example/api/iconik/assets/31e32478/file',
      expect.anything()
    );
  });

  it.each([
    [
      'data.asset_id',
      { data: { asset_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4' } }
    ],
    [
      'object_id',
      {
        event_type: 'assets',
        realm: 'metadata',
        object_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
        data: { metadata_values: {} }
      }
    ]
  ])(
    'routes asset update webhooks identified by %s to the metadata endpoint',
    async (_, payload) => {
      fetchMock.mockResolvedValue(new Response(null, { status: 200 }));
      const body = JSON.stringify(payload);

      await expect(
        handler({ Records: [record('update', body, 'asset/update')] })
      ).resolves.toEqual({ batchItemFailures: [] });
      expect(fetchMock).toHaveBeenCalledWith(
        'https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/metadata',
        expect.objectContaining({ method: 'PUT', body })
      );
    }
  );

  it.each([
    [
      'asset create',
      '{"data":{"asset_id":"31e32478"}}',
      'asset/create',
      'asset/create forwarding is disabled'
    ],
    [
      'closed file update',
      '{"data":{"asset_id":"31e32478","status":"CLOSED"}}',
      'file/update',
      'file/update forwarding is disabled'
    ],
    [
      'publish without an asset ID',
      '{"data":{}}',
      'asset/publish',
      'missing or invalid data.asset_id or object_id'
    ],
    [
      'open file update',
      '{"data":{"asset_id":"31e32478","status":"OPEN"}}',
      'file/update',
      'file/update forwarding is disabled'
    ],
    [
      'update without an asset ID',
      '{"object_id":"../../webhook","data":{}}',
      'asset/update',
      'missing or invalid data.asset_id or object_id'
    ],
    ['unknown type', '{}', 'asset/delete', 'unknown webhookType'],
    ['legacy test type', '{}', 'test', 'unknown webhookType'],
    ['missing type', '{}', undefined, 'unknown webhookType']
  ])('discards messages with %s', async (_, body, webhookType, reason) => {
    await expect(
      handler({ Records: [record('bad', body, webhookType)] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).not.toHaveBeenCalled();
    expect(console.error).toHaveBeenCalledWith(
      JSON.stringify({
        message: `Discarding webhook: ${reason}`,
        sqsMessageId: 'bad',
        webhookType,
        payload: JSON.parse(body) as unknown
      })
    );
  });

  it('discards invalid JSON and continues processing valid messages', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));

    await expect(
      handler({
        Records: [
          record('invalid', 'not json', 'asset/update'),
          record('valid', '{"object_id":"31e32478"}', 'asset/update')
        ]
      })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/assets/31e32478/metadata',
      expect.objectContaining({ body: '{"object_id":"31e32478"}' })
    );
    expect(console.error).toHaveBeenCalledWith(
      JSON.stringify({
        message: 'Discarding webhook with invalid JSON',
        sqsMessageId: 'invalid',
        webhookType: 'asset/update'
      })
    );
  });

  it('retries only messages whose requests fail', async () => {
    fetchMock
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockResolvedValueOnce(new Response(null, { status: 404 }))
      .mockResolvedValueOnce(new Response(null, { status: 500 }))
      .mockRejectedValueOnce(new Error('network failure'));

    await expect(
      handler({
        Records: [
          record('success', '{"object_id":"31e32478"}', 'asset/update'),
          record(
            'missing-endpoint',
            '{"object_id":"31e32478"}',
            'asset/update'
          ),
          record('server-error', '{"object_id":"31e32478"}', 'asset/update'),
          record('network-error', '{"object_id":"31e32478"}', 'asset/update')
        ]
      })
    ).resolves.toEqual({
      batchItemFailures: [
        { itemIdentifier: 'missing-endpoint' },
        { itemIdentifier: 'server-error' },
        { itemIdentifier: 'network-error' }
      ]
    });
    expect(console.error).toHaveBeenCalledTimes(3);
  });

  it.each(['hostname', 'hmac-secret'])(
    'fails the batch if the %s secret is empty',
    async missing => {
      readSecretMock.mockImplementation(name =>
        Promise.resolve(name.endsWith(`/${missing}`) ? '' : 'value')
      );

      await expect(handler({ Records: [record('first')] })).rejects.toThrow(
        'secret is empty'
      );
      expect(fetchMock).not.toHaveBeenCalled();
    }
  );

  it('fails the batch if Secrets Manager fails', async () => {
    readSecretMock.mockRejectedValue(new Error('Secrets Manager unavailable'));

    await expect(handler({ Records: [record('first')] })).rejects.toThrow(
      'Secrets Manager unavailable'
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
