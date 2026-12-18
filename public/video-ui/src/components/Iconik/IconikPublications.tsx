import moment from 'moment';
import React, { useEffect, useState } from 'react';
import { useDispatch } from 'react-redux';
import { showError } from '../../slices/error';
import { AppDispatch } from '../../util/setupStore';
import {
  getIconikPublications,
  IconikPublication
} from '../../services/IconikApi';

const platformNames: Record<string, string> = {
  tiktok: 'TikTok',
  instagram: 'Instagram'
};

export function IconikPublications({ atomId }: { atomId: string }) {
  const dispatch = useDispatch<AppDispatch>();
  const [isLoading, setIsLoading] = useState(true);
  const [unavailableReason, setUnavailableReason] = useState<
    null | 'feature-disabled' | 'no-iconik-asset'
  >(null);
  const [publications, setPublications] = useState<IconikPublication[]>([]);

  useEffect(() => {
    setIsLoading(true);
    setUnavailableReason(null);

    getIconikPublications(atomId)
      .then(publications => {
        setPublications(publications);
        setIsLoading(false);
      })
      .catch(e => {
        if (e instanceof Response && e.status === 503) {
          setUnavailableReason('feature-disabled');
        } else if (e instanceof Response && e.status === 404) {
          setUnavailableReason('no-iconik-asset');
        } else {
          dispatch(showError('Failed to fetch publications from Iconik', e));
        }
        setIsLoading(false);
      });
  }, [atomId, dispatch]);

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
      ) : publications.length === 0 ? (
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
                  {publication.status.charAt(0) +
                    publication.status.slice(1).toLowerCase()}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}
