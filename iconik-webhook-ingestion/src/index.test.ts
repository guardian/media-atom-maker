import type { SQSEvent, SQSRecord } from 'aws-lambda';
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

  it('posts the original JSON body with an HMAC signature', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    const body = '{ "example": "webhook" }';
    const event: SQSEvent = { Records: [record('first', body)] };

    await expect(handler(event)).resolves.toEqual({ batchItemFailures: [] });
    expect(readSecretMock).toHaveBeenCalledWith(
      'media-service/CODE/media-atom-maker/hostname'
    );
    expect(readSecretMock).toHaveBeenCalledWith(
      'media-service/CODE/media-atom-maker/hmac-secret'
    );
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/webhook',
      expect.objectContaining({
        method: 'POST',
        body,
        redirect: 'error',
        headers: {
          'Content-Type': 'application/json',
          'X-Gu-Tools-HMAC-Date': 'Mon, 07 Dec 2026 15:00:00 GMT',
          'X-Gu-Tools-HMAC-Token':
            'HMAC Gyvj/4PRmI0NjAi+7n8hEO/qVO/+/cUd0z+TKYJ+XvE=',
          'X-Gu-Tools-Service-Name': 'iconik-webhook-ingestion'
        }
      })
    );
  });

  it('routes test webhooks to the test endpoint', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));

    await expect(
      handler({ Records: [record('first', '{}', 'test')] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/webhook',
      expect.objectContaining({ body: '{}' })
    );
  });

  it('routes asset create webhooks using data.asset_id', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));
    const body = JSON.stringify({
      event_type: 'assets',
      object_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
      realm: 'files',
      operation: 'create',
      data: {
        asset_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
        id: '32e37242-f31c-11f1-b869-622fed8c3303'
      }
    });

    await expect(
      handler({ Records: [record('asset', body, 'asset/create')] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/atom',
      expect.objectContaining({ method: 'POST', body })
    );
  });

  it('routes CLOSED file update webhooks to the upload endpoint', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));
    const body = JSON.stringify({
      event_type: 'files',
      object_id: '32e37242-f31c-11f1-b869-622fed8c3303',
      operation: 'update',
      data: {
        asset_id: '31e32478-f31c-11f1-a5ea-9e51821fafe4',
        id: '32e37242-f31c-11f1-b869-622fed8c3303',
        status: 'CLOSED'
      }
    });

    await expect(
      handler({ Records: [record('file', body, 'file/update')] })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/upload',
      expect.objectContaining({ method: 'POST', body })
    );
  });

  it('routes asset publish webhooks to the publications endpoint', async () => {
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
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/publications',
      expect.objectContaining({ method: 'POST', body })
    );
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
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/assets/31e32478-f31c-11f1-a5ea-9e51821fafe4/publications',
      expect.objectContaining({ method: 'POST', body })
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
        expect.objectContaining({ method: 'POST', body })
      );
    }
  );

  it.each([
    ['missing data', '{}', 'asset/create', 'missing or invalid data.asset_id'],
    [
      'unsafe asset_id',
      '{"data":{"asset_id":"../../webhook"}}',
      'asset/create',
      'missing or invalid data.asset_id'
    ],
    [
      'publish without an asset ID',
      '{"data":{}}',
      'asset/publish',
      'missing or invalid data.asset_id or object_id'
    ],
    [
      'file without asset_id',
      '{"data":{"status":"CLOSED"}}',
      'file/update',
      'missing or invalid data.asset_id'
    ],
    [
      'file that is not CLOSED',
      '{"data":{"asset_id":"31e32478","status":"OPEN"}}',
      'file/update',
      'file is not CLOSED'
    ],
    [
      'update without an asset ID',
      '{"object_id":"../../webhook","data":{}}',
      'asset/update',
      'missing or invalid data.asset_id or object_id'
    ],
    ['unknown type', '{}', 'asset/delete', 'unknown webhookType']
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
        Records: [record('invalid', 'not json'), record('valid', 'null')]
      })
    ).resolves.toEqual({ batchItemFailures: [] });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledWith(
      'https://mam.example/api/iconik/webhook',
      expect.objectContaining({ body: 'null' })
    );
    expect(console.error).toHaveBeenCalledWith(
      JSON.stringify({
        message: 'Discarding webhook with invalid JSON',
        sqsMessageId: 'invalid'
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
          record('success'),
          record('missing-endpoint'),
          record('server-error'),
          record('network-error')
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
