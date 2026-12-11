import moment from 'moment';
import React, { useEffect, useState } from 'react';
import { Tab, TabPanel } from 'react-tabs';
import {
  getIconikPublications,
  IconikPublication
} from '../../../services/IconikApi';

export const PublicationsTab = (props: React.ComponentProps<typeof Tab>) => (
  <Tab {...props}>Off-platform publications</Tab>
);

PublicationsTab.tabsRole = Tab.tabsRole;

export const PublicationsTabPanel = (
  props: Omit<React.ComponentProps<typeof TabPanel>, 'children'>
) => (
  <TabPanel {...props}>
    <Publications />
  </TabPanel>
);

PublicationsTabPanel.tabsRole = TabPanel.tabsRole;

const platformNames: Record<string, string> = {
  tiktok: 'TikTok',
  instagram: 'Instagram',
  facebook: 'Facebook',
  youtube: 'YouTube'
};

const platformName = (destinationType?: string) =>
  destinationType
    ? (platformNames[destinationType.toLowerCase()] ?? destinationType)
    : '-';

const statusName = (status?: string) =>
  status ? status.charAt(0) + status.slice(1).toLowerCase() : '-';

type LoadState =
  | { status: 'loading' }
  | { status: 'loaded'; publications: IconikPublication[] }
  | { status: 'error'; message: string };

// TODO: Atoms don't keep track of their Iconik asset yet, so for the spike the
// asset id is taken from the `assetId` query param of the page url
const getAssetId = () =>
  new URLSearchParams(window.location.search).get('assetId');

function Publications() {
  const assetId = getAssetId();
  const [state, setState] = useState<LoadState>({ status: 'loading' });

  useEffect(() => {
    if (!assetId) {
      return;
    }
    let cancelled = false;
    setState({ status: 'loading' });
    getIconikPublications(assetId)
      .then(publications => {
        if (!cancelled) {
          setState({ status: 'loaded', publications });
        }
      })
      .catch(e => {
        console.error(`Failed to fetch publications of asset ${assetId}`, e);
        if (!cancelled) {
          setState({
            status: 'error',
            message: 'Failed to fetch publications from Iconik'
          });
        }
      });
    return () => {
      cancelled = true;
    };
  }, [assetId]);

  if (!assetId) {
    return (
      <p>
        Add an <code>assetId</code> query param to the page url to see the
        publications of that Iconik asset.
      </p>
    );
  }
  if (state.status === 'loading') {
    return <p>Loading...</p>;
  }
  if (state.status === 'error') {
    return <p>{state.message}</p>;
  }
  if (state.publications.length === 0) {
    return <p>No publications found for this Iconik asset.</p>;
  }

  return (
    <table className="table table--full-width">
      <thead>
        <tr className="table__header-row">
          <th>Platform</th>
          <th>Account</th>
          <th>Published at</th>
          <th>Status</th>
          <th>Possible version</th>
        </tr>
      </thead>
      <tbody>
        {state.publications.map(publication => (
          <tr key={publication.id}>
            <td>{platformName(publication.destinationType)}</td>
            <td>
              {publication.destinationName
                ? `@${publication.destinationName}`
                : '-'}
            </td>
            <td>
              {publication.publishedAt
                ? moment(publication.publishedAt).format('D MMM YYYY, HH:mm')
                : '-'}
            </td>
            <td>{statusName(publication.status)}</td>
            <td>{publication.possibleVersionId ?? '-'}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
