import moment from 'moment';
import React from 'react';
import { getIconikPublications } from '../../services/IconikApi';
import Icon from '../Icon';
import { useFetchIconikAssetData } from './useFetchIconikAssetData';

const platformNames: Record<string, string> = {
  tiktok: 'TikTok',
  instagram: 'Instagram'
};

export function IconikPublications({ atomId }: { atomId: string }) {
  const {
    data: publications,
    isLoading,
    unavailableReason
  } = useFetchIconikAssetData({
    atomId,
    fetchData: getIconikPublications,
    errorMessage: 'Could not retrieve publications from Iconik'
  });

  if (unavailableReason === 'feature-disabled') {
    return null;
  }

  return (
    <div>
      <header className="video__detailbox__header">
        Off-platform publications
      </header>

      {isLoading ? (
        <p>Loading publications from Iconik...</p>
      ) : unavailableReason === 'no-iconik-asset' ? (
        <p>No Iconik asset associated with this video.</p>
      ) : !publications || publications.length === 0 ? (
        <p>No publications found for this Iconik asset.</p>
      ) : (
        <table className="table table--full-width">
          <thead>
            <tr className="table__header-row">
              <th>Platform</th>
              <th>Account</th>
              <th>Title</th>
              <th>Published at</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {publications.map(publication => (
              <tr key={publication.id}>
                <td>
                  {platformNames[publication.destinationType.toLowerCase()] ??
                    publication.destinationType}
                </td>
                <td>@{publication.destinationName}</td>
                <td className="table__cell--wrap">{publication.title}</td>
                <td>
                  {moment(publication.publishedAt).format('D MMM YYYY, HH:mm')}
                </td>
                <td>
                  <span className="iconik-publication__status">
                    {publication.status.charAt(0) +
                      publication.status.slice(1).toLowerCase()}
                    {publication.externalLink && (
                      <a
                        href={publication.externalLink}
                        title="View post"
                        aria-label="View post"
                        target="_blank"
                        rel="noopener noreferrer"
                      >
                        <Icon icon="open_in_new" />
                      </a>
                    )}
                  </span>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}
