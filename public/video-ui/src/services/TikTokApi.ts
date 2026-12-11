import { apiRequest } from './apiRequest';

export type TikTokPostStatus =
  | { status: 'processing' }
  | { status: 'posted' }
  | { status: 'failed'; error: string };

export function postToTikTok(atomId: string, caption: string) {
  return apiRequest<TikTokPostStatus, { caption: string }>({
    url: `/api/tiktok/test/${atomId}`,
    method: 'post',
    headers: {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      'Csrf-Token': (window as any).guardian.csrf.token
    },
    data: { caption }
  });
}

export function getTikTokPostStatus(atomId: string) {
  return apiRequest<TikTokPostStatus>({
    url: `/api/tiktok/test/${atomId}`
  });
}
