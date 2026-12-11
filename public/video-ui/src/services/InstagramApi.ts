import { apiRequest } from './apiRequest';

export type InstagramPostResult = {
  id: string;
  permalink: string;
};

export function postToInstagram(atomId: string, caption: string) {
  return apiRequest<InstagramPostResult, { caption: string }>({
    url: `/api/instagram/test/${atomId}`,
    method: 'post',
    headers: {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      'Csrf-Token': (window as any).guardian.csrf.token
    },
    data: { caption }
  });
}
