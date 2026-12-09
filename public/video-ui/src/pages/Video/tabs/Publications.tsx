import moment from 'moment';
import React, { useEffect, useState } from 'react';
import { Tab, TabPanel } from 'react-tabs';
import {
  getIconikPublications,
  IconikPublications
} from '../../../services/IconikApi';

export const PublicationsTab = (props: React.ComponentProps<typeof Tab>) => (
  <Tab {...props}>Off-platform publications</Tab>
);

PublicationsTab.tabsRole = Tab.tabsRole;

export const PublicationsTabPanel = ({
  atomId,
  ...props
}: Omit<React.ComponentProps<typeof TabPanel>, 'children'> & {
  atomId: string;
}) => (
  <TabPanel {...props}>
    <Publications atomId={atomId} />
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
  | { status: 'loaded'; data: IconikPublications }
  | { status: 'error'; message: string };

const pollIntervalMs = 30_000;

const formatDate = (date: string) => moment(date).format('D MMM YYYY, HH:mm');

// Publications are stored by MAM when Iconik sends a publish webhook, so poll
// to pick up new ones while the tab is open
function Publications({ atomId }: { atomId: string }) {
  const [state, setState] = useState<LoadState>({ status: 'loading' });

  useEffect(() => {
    let cancelled = false;
    const load = () =>
      getIconikPublications(atomId)
        .then(data => {
          if (!cancelled) {
            setState({ status: 'loaded', data });
          }
        })
        .catch(e => {
          console.error(`Failed to fetch publications of atom ${atomId}`, e);
          // Keep showing the last loaded publications if a later poll fails
          if (!cancelled) {
            setState(current =>
              current.status === 'loaded'
                ? current
                : {
                    status: 'error',
                    message: 'Failed to fetch publications'
                  }
            );
          }
        });

    setState({ status: 'loading' });
    load();
    const interval = window.setInterval(load, pollIntervalMs);
    return () => {
      cancelled = true;
      window.clearInterval(interval);
    };
  }, [atomId]);

  if (state.status === 'loading') {
    return <p>Loading...</p>;
  }
  if (state.status === 'error') {
    return <p>{state.message}</p>;
  }
  const { publications, updatedAt } = state.data;
  if (publications.length === 0) {
    return <p>No publications from Iconik yet.</p>;
  }

  return (
    <>
      {updatedAt && <p>Last updated {formatDate(updatedAt)}</p>}
      <table className="table table--full-width">
        <thead>
          <tr className="table__header-row">
            <th>Platform</th>
            <th>Account</th>
            <th>Published at</th>
            <th>Status</th>
          </tr>
        </thead>
        <tbody>
          {publications.map(publication => (
            <tr key={publication.id}>
              <td>{platformName(publication.destinationType)}</td>
              <td>
                {publication.destinationName
                  ? `@${publication.destinationName}`
                  : '-'}
              </td>
              <td>
                {publication.publishedAt
                  ? formatDate(publication.publishedAt)
                  : '-'}
              </td>
              <td>{statusName(publication.status)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}
