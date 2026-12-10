import React, { useEffect, useState } from 'react';
import { useSelector } from 'react-redux';
import { Tab, TabPanel } from 'react-tabs';
import Icon from '../../../components/Icon';
import {
  getIconikAsset,
  getIconikItemById,
  IconikAssetLink,
  IconikItemType
} from '../../../services/IconikApi';
import { Video } from '../../../services/VideosApi';
import { RootState } from '../../../util/setupStore';

export const IconikTab = ({ disabled, ...rest }: { disabled: boolean }) => {
  return (
    <Tab disabled={disabled} {...rest}>
      Iconik
    </Tab>
  );
};

IconikTab.tabsRole = Tab.tabsRole;

export const IconikTabPanel = ({ video, ...rest }: { video: Video }) => {
  const [assetLink, setAssetLink] = useState<IconikAssetLink | undefined>();

  useEffect(() => {
    setAssetLink(undefined);
    let cancelled = false;
    // A failure just means there's no linked asset (or it can't be found yet)
    getIconikAsset(video.id)
      .then(link => !cancelled && setAssetLink(link))
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [video.id]);

  return (
    <TabPanel {...rest}>
      <div className="form__group">
        {assetLink && (
          <div>
            <header className="video__detailbox__header">Iconik asset</header>
            <div className="form__section">
              <a
                className="button inline-block"
                target="_blank"
                rel="noopener noreferrer"
                href={assetLink.url}
              >
                <Icon icon="open_in_new" className="icon__edit">
                  Open asset in Iconik
                </Icon>
              </a>
            </div>
          </div>
        )}
        {video.iconikData && (
          <div>
            <header className="video__detailbox__header">Iconik</header>
            <div className="form__section">
              <ReadOnlyIconikItem
                label={'Working Group'}
                id={video.iconikData?.workingGroupId}
                itemType="working-groups"
              />
              <ReadOnlyIconikItem
                label={'Commission'}
                id={video.iconikData?.commissionId}
                itemType="commissions"
              />
              <ReadOnlyIconikItem
                label={'Project'}
                id={video.iconikData?.projectId}
                itemType="projects"
              />
              {video.iconikData?.projectId && (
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
            </div>
          </div>
        )}
        {!video.iconikData && !assetLink && (
          <p>
            No Iconik data associated with this video yet. Associations can be
            added in the &quot;upload&quot; view.
          </p>
        )}
      </div>
    </TabPanel>
  );
};

IconikTabPanel.tabsRole = TabPanel.tabsRole;

function ReadOnlyIconikItem({
  label,
  itemType,
  id
}: {
  label: string;
  itemType: IconikItemType;
  id?: string;
}) {
  const [title, setTitle] = useState(id ? 'Loading...' : 'Not set');

  useEffect(() => {
    if (id) {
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
      <p className="details-list__field">{title}</p>
    </div>
  );
}
