import React, { useEffect, useState } from 'react';
import { Tab, TabPanel } from 'react-tabs';
import Icon from '../../../components/Icon';
import { IconikPublications } from '../../../components/Iconik/IconikPublications';
import {
  getIconikAsset,
  getIconikItemById,
  IconikItemType
} from '../../../services/IconikApi';
import { useFetchIconikAssetData } from '../../../components/Iconik/useFetchIconikAssetData';
import { Video } from '../../../services/VideosApi';

export const IconikTab = ({ disabled, ...rest }: { disabled: boolean }) => {
  return (
    <Tab disabled={disabled} {...rest}>
      Iconik
    </Tab>
  );
};

IconikTab.tabsRole = Tab.tabsRole;

export const IconikTabPanel = ({ video, ...rest }: { video: Video }) => {
  const { data: iconikAsset } = useFetchIconikAssetData({
    atomId: video.id,
    fetchData: getIconikAsset,
    errorMessage: 'Could not retrieve associated Iconik asset'
  });

  return (
    <TabPanel {...rest}>
      <div className="form__group react-tabs__tab-content">
        {(video.iconikData || iconikAsset) && (
          <div>
            <header className="video__detailbox__header">Iconik</header>
            <div className="form__section">
              {video.iconikData && (
                <>
                  <ReadOnlyIconikItem
                    label={'Working Group'}
                    id={video.iconikData.workingGroupId}
                    itemType="working-groups"
                  />
                  <ReadOnlyIconikItem
                    label={'Commission'}
                    id={video.iconikData.commissionId}
                    itemType="commissions"
                  />
                  <ReadOnlyIconikItem
                    label={'Project'}
                    id={video.iconikData.projectId}
                    itemType="projects"
                  />
                  {video.iconikData.projectId && (
                    <a
                      className="button inline-block"
                      target="_blank"
                      rel="noopener noreferrer"
                      href={`https://app.iconik.io/collection/${video.iconikData.projectId}`}
                    >
                      <Icon icon="open_in_new" className="icon__edit">
                        Open project in Iconik
                      </Icon>
                    </a>
                  )}
                </>
              )}
              {iconikAsset && (
                <>
                  <ReadOnlyIconikItem
                    label={'Asset'}
                    id={iconikAsset.id}
                    // @TODO: Update to Iconik asset title or atom title once we're reading metadata from Iconik asset
                    value={iconikAsset.id}
                  />
                  <span>
                    <a
                      className="button inline-block"
                      target="_blank"
                      rel="noopener noreferrer"
                      href={`https://app.iconik.io/asset/${iconikAsset.id}`}
                    >
                      <Icon icon="open_in_new" className="icon__edit">
                        Open asset in Iconik
                      </Icon>
                    </a>
                  </span>
                </>
              )}
            </div>
          </div>
        )}

        {!video.iconikData && !iconikAsset && (
          <p>
            No Iconik project associated with this video yet. Associations can
            be added in the{' '}
            <a href={`/videos/${video.id}/upload`}>&quot;upload&quot; view</a>.
          </p>
        )}

        {iconikAsset && <IconikPublications atomId={video.id} />}
      </div>
    </TabPanel>
  );
};

IconikTabPanel.tabsRole = TabPanel.tabsRole;

function ReadOnlyIconikItem({
  label,
  id,
  itemType,
  value
}: {
  label: string;
  id?: string;
} & (
  | { itemType: IconikItemType; value?: never }
  | { value: string; itemType?: never }
)) {
  const [title, setTitle] = useState(id ? 'Loading...' : 'Not set');

  useEffect(() => {
    if (id && itemType) {
      getIconikItemById(id, itemType)
        .then(data => setTitle(data.title))
        .catch(e => {
          const errorMessage = `Failed to lookup Iconik ${itemType} with ID '${id}'`;
          console.error(errorMessage, e);
          setTitle(errorMessage);
        });
    }
  }, [id, itemType]);

  return (
    <div>
      <p className="details-list__title">{label}</p>
      <p className="details-list__field">{value || title || 'Not set'}</p>
    </div>
  );
}
