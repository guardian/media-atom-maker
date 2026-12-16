import { apiRequest } from './apiRequest';

export type InstagramContainerStatus = {
  status: string;
  detail?: string;
  finished: boolean;
  failed: boolean;
};

export type InstagramPublished = {
  mediaId: string;
  permalink?: string;
};

const csrf = () => ({ 'Csrf-Token': window.guardian.csrf.token });

export const createInstagramContainer = (atomId: string) =>
  apiRequest<{ containerId: string }>({
    url: `/api/instagram/atoms/${atomId}/containers`,
    method: 'post',
    headers: csrf()
  });

export const getInstagramContainer = (containerId: string) =>
  apiRequest<InstagramContainerStatus>({
    url: `/api/instagram/containers/${containerId}`
  });

export const publishInstagramContainer = (containerId: string) =>
  apiRequest<InstagramPublished>({
    url: `/api/instagram/containers/${containerId}/publish`,
    method: 'post',
    headers: csrf()
  });
