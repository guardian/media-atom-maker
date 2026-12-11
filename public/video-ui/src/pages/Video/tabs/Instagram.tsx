import React, { useState } from 'react';
import { Tab, TabPanel } from 'react-tabs';
import {
  InstagramPostResult,
  postToInstagram
} from '../../../services/InstagramApi';
import type { Video } from '../../../services/VideosApi';

const captionLimit = 2200;

export const InstagramTab = ({ disabled, ...rest }: { disabled: boolean }) => (
  <Tab disabled={disabled} {...rest}>
    Instagram
  </Tab>
);

InstagramTab.tabsRole = Tab.tabsRole;

type PostState =
  | { status: 'idle' }
  | { status: 'posting' }
  | { status: 'posted'; result: InstagramPostResult }
  | { status: 'failed'; message: string };

export const InstagramTabPanel = ({ video, ...rest }: { video: Video }) => {
  const [caption, setCaption] = useState(video.title);
  const [state, setState] = useState<PostState>({ status: 'idle' });

  const mp4 = video.assets.find(
    asset =>
      asset.platform === 'Url' &&
      asset.mimeType === 'video/mp4' &&
      asset.version === video.activeVersion
  );

  const post = () => {
    setState({ status: 'posting' });
    postToInstagram(video.id, caption)
      .then(result => setState({ status: 'posted', result }))
      .catch(async error => {
        const body = error instanceof Response ? await error.text() : '';
        setState({
          status: 'failed',
          message: body || 'Failed to post to Instagram'
        });
      });
  };

  return (
    <TabPanel {...rest}>
      <div className="form__group">
        <header className="video__detailbox__header">Instagram</header>
        <div className="form__section">
          <p className="details-list__title">Account</p>
          <p className="details-list__field">fnoa.kes (test account)</p>

          <p className="details-list__title">Video</p>
          {mp4 ? (
            <video src={mp4.id} controls style={{ maxWidth: '240px' }} />
          ) : (
            <p className="details-list__field">
              This atom has no active self-hosted mp4 to post.
            </p>
          )}

          <label className="form__label" htmlFor="instagram-caption">
            Caption
          </label>
          <textarea
            id="instagram-caption"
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
            disabled={!mp4 || state.status === 'posting'}
            onClick={post}
          >
            {state.status === 'posting' ? 'Posting…' : 'Post to Instagram'}
          </button>

          {state.status === 'posting' && (
            <p className="details-list__field">
              Instagram is processing the video, which can take a few minutes.
            </p>
          )}
          {state.status === 'posted' && (
            <p className="details-list__field">
              Posted:{' '}
              <a
                href={state.result.permalink}
                target="_blank"
                rel="noopener noreferrer"
              >
                {state.result.permalink}
              </a>
            </p>
          )}
          {state.status === 'failed' && (
            <p className="details-list__field">{state.message}</p>
          )}
        </div>
      </div>
    </TabPanel>
  );
};

InstagramTabPanel.tabsRole = TabPanel.tabsRole;
