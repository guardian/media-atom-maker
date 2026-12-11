import { apiRequest } from './apiRequest';

export type InstagramPostStatus =
  | { status: 'processing' }
  | { status: 'posted'; permalink: string }
  | { status: 'failed'; error: string };

export function postToInstagram(atomId: string, caption: string) {
  return apiRequest<InstagramPostStatus, { caption: string }>({
    url: `/api/instagram/test/${atomId}`,
    method: 'post',
    headers: {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      'Csrf-Token': (window as any).guardian.csrf.token
    },
    data: { caption }
  });
}

export function getInstagramPostStatus(atomId: string) {
  return apiRequest<InstagramPostStatus>({
    url: `/api/instagram/test/${atomId}`
  });
}
