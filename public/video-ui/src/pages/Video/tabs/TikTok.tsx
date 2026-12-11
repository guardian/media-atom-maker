import React, { useEffect, useState } from 'react';
import { Tab, TabPanel } from 'react-tabs';
import {
  getTikTokPostStatus,
  postToTikTok,
  TikTokPostStatus
} from '../../../services/TikTokApi';
import type { Video } from '../../../services/VideosApi';

const captionLimit = 2200;
const pollIntervalMs = 5000;

export const TikTokTab = ({ disabled, ...rest }: { disabled: boolean }) => (
  <Tab disabled={disabled} {...rest}>
    TikTok
  </Tab>
);

TikTokTab.tabsRole = Tab.tabsRole;

type PostState = { status: 'idle' } | TikTokPostStatus;

const errorMessage = async (error: unknown) =>
  (error instanceof Response && (await error.text())) ||
  'Failed to post to TikTok';

export const TikTokTabPanel = ({ video, ...rest }: { video: Video }) => {
  const [caption, setCaption] = useState(video.title);
  const [state, setState] = useState<PostState>({ status: 'idle' });

  const mp4 = video.assets.find(
    asset =>
      asset.platform === 'Url' &&
      asset.mimeType === 'video/mp4' &&
      asset.version === video.activeVersion
  );

  // TikTok processes the video in the background, so the status is polled
  // until the post is published or has failed. A 404 means nothing was started.
  useEffect(() => {
    if (state.status !== 'idle' && state.status !== 'processing') {
      return;
    }
    const refresh = () =>
      getTikTokPostStatus(video.id)
        .then(setState)
        .catch(() => undefined);
    if (state.status === 'idle') {
      refresh();
      return;
    }
    const timer = setInterval(refresh, pollIntervalMs);
    return () => clearInterval(timer);
  }, [video.id, state.status]);

  const post = () => {
    setState({ status: 'processing' });
    postToTikTok(video.id, caption)
      .then(setState)
      .catch(async error =>
        setState({ status: 'failed', error: await errorMessage(error) })
      );
  };

  return (
    <TabPanel {...rest}>
      <div className="form__group">
        <header className="video__detailbox__header">TikTok</header>
        <div className="form__section">
          <p className="details-list__title">Account</p>
          <p className="details-list__field">Test account</p>

          <p className="details-list__title">Visibility</p>
          <p className="details-list__field">
            Only me (TikTok only allows private posts until the app has been
            audited)
          </p>

          <p className="details-list__title">Video</p>
          {mp4 ? (
            <video src={mp4.id} controls style={{ maxWidth: '240px' }} />
          ) : (
            <p className="details-list__field">
              This atom has no active self-hosted mp4 to post.
            </p>
          )}

          <label className="form__label" htmlFor="tiktok-caption">
            Caption
          </label>
          <textarea
            id="tiktok-caption"
            className="form__field form__field--multiline"
            style={{ height: '120px' }}
            value={caption}
            maxLength={captionLimit}
            onChange={e => setCaption(e.target.value)}
          />
          <p className="details-list__field">
            {caption.length}/{captionLimit}
          </p>

          <button
            className="btn"
            disabled={!mp4 || state.status === 'processing'}
            onClick={post}
          >
            {state.status === 'processing' ? 'Posting…' : 'Post to TikTok'}
          </button>

          {state.status === 'processing' && (
            <p className="details-list__field">
              TikTok is processing the video, which can take a few minutes.
            </p>
          )}
          {state.status === 'posted' && (
            <p className="details-list__field">
              Posted privately. Check the TikTok app for the post.
            </p>
          )}
          {state.status === 'failed' && (
            <p className="details-list__field">{state.error}</p>
          )}
        </div>
      </div>
    </TabPanel>
  );
};

TikTokTabPanel.tabsRole = TabPanel.tabsRole;
