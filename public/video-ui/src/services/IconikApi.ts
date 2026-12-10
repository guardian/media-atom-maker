import { apiRequest } from './apiRequest';

export type IconikItemType = 'commissions' | 'projects' | 'working-groups';

export type IconikWorkingGroup = {
  id: string;
  title: string;
};

export type IconikCommission = {
  id: string;
  title: string;
  workingGroupId: string;
  year?: string;
};

export type IconikProject = {
  id: string;
  title: string;
  status: string;
  commissionId: string;
  workingGroupId: string;
};

export function getIconikWorkingGroups() {
  return apiRequest<IconikWorkingGroup[]>({
    url: '/api/iconik/working-groups'
  });
}

export function getIconikCommissionsForWorkingGroup({
  workingGroupId
}: {
  workingGroupId: string;
}) {
  return apiRequest<IconikCommission[]>({
    url: `/api/iconik/working-groups/${workingGroupId}/commissions`
  });
}

export function getIconikProjectsForCommission({
  commissionId
}: {
  commissionId: string;
}) {
  return apiRequest<IconikProject[]>({
    url: `/api/iconik/commissions/${commissionId}/projects`
  });
}

export function getIconikItemById(id: string, itemType: IconikItemType) {
  return apiRequest<IconikProject | IconikCommission>({
    url: `/api/iconik/${itemType}/${id}`
  });
}

export type IconikPublication = {
  id: string;
  destinationType?: string;
  destinationName?: string;
  publishedAt?: string;
  status?: string;
};

export type IconikPublications = {
  publications: IconikPublication[];
  updatedAt?: string;
};

export function getIconikPublications(atomId: string) {
  return apiRequest<IconikPublications>({
    url: `/api/atoms/${encodeURIComponent(atomId)}/iconik-publications`
  });
}

export type IconikAssetLink = {
  assetId: string;
  url: string;
};

// Rejects with a 404 when the atom wasn't created from an Iconik asset
export function getIconikAsset(atomId: string) {
  return apiRequest<IconikAssetLink>({
    url: `/api/atoms/${encodeURIComponent(atomId)}/iconik-asset`
  });
}
