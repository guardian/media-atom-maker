import React from 'react';
import { Link } from 'react-router';
import { TabList, Tabs } from 'react-tabs';
import ReactTooltip from 'react-tooltip';
import Cinemagraph from '../../../images/cinemagraph.svg?react';
import Loop from '../../../images/loop.svg?react';
import NonYoutube from '../../../images/nonyoutube.svg?react';
import Youtube from '../../../images/youtube.svg?react';
import Icon from '../../components/Icon';
import VideoImages from '../../components/VideoImages/VideoImages';
import VideoPreview from '../../components/VideoPreview/VideoPreview';
import VideoSelectBar from '../../components/VideoSelectBar/VideoSelectBar';
import { formNames } from '../../constants/formNames';
import { canonicalVideoPageExists } from '../../util/canonicalVideoPageExists';
import { isVideoPublished } from '../../util/isVideoPublished';
import VideoUtils from '../../util/video';
import { FurnitureTab, FurnitureTabPanel } from './tabs/Furniture';
import { IconikTab, IconikTabPanel } from './tabs/Iconik';
import { InstagramTab, InstagramTabPanel } from './tabs/Instagram';
import { ManagementTab, ManagementTabPanel } from './tabs/Management';
import { PlutoTab, PlutoTabPanel } from './tabs/Pluto';
import { TargetingTab, TargetingTabPanel } from './tabs/Targeting';
import { TikTokTab, TikTokTabPanel } from './tabs/TikTok';
import { UsageTab, UsageTabPanel } from './tabs/Usage';
import { WorkflowTab, WorkflowTabPanel } from './tabs/Workflow';
import {
  YoutubeFurnitureTab,
  YoutubeFurnitureTabPanel
} from './tabs/YoutubeFurniture';
import { hasIconikOrPlutoProject } from '../../util/hasIconikOrPlutoProject';

type Props = {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  video?: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  params: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  warningActions: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  videoActions: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  workflowActions: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  videoEditOpen: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  config: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  formErrorActions: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  cropOptions: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  publishedVideo: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  workflow: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  checkedFormFields: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  usages: any;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  isSaving: any;
};

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type State = any;

class VideoDisplay extends React.Component<Props, State> {
  constructor(props: Props) {
    super(props);
    this.state = {
      editingFurniture: false,
      editingYoutubeFurniture: false,
      editingWorkflow: false
    };

    this.getVideo();
    this.getWorkflowState();
    this.getUsages();
  }
  iconMap = {
    Youtube: <Youtube />,
    Loop: <Loop />,
    Cinemagraph: <Cinemagraph />,
    Default: <NonYoutube />
  };

  componentDidUpdate(prevProps: Props) {
    const video =
      this.props.video && this.props.params.id === this.props.video.id
        ? this.props.video
        : undefined;

    const prevVideo =
      prevProps.video && prevProps.params.id === prevProps.video.id
        ? prevProps.video
        : undefined;

    if (!video) {
      return;
    }

    const statusChanged =
      !prevVideo ||
      hasIconikOrPlutoProject(video) !== hasIconikOrPlutoProject(prevVideo);

    if (!statusChanged) {
      return;
    }

    if (!hasIconikOrPlutoProject(video)) {
      this.props.warningActions.showWarning(
        'Click "Edit Assets" to add missing Iconik data'
      );
    }
  }

  getVideo() {
    this.props.videoActions.getVideo(this.props.params.id);
  }

  getWorkflowState() {
    this.props.workflowActions.getStatus({ id: this.props.params.id });
  }

  getUsages() {
    this.props.videoActions.fetchUsages(this.props.params.id);
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  saveAndUpdateVideo = (video: any) => {
    return this.props.videoActions.saveVideo(video);
  };

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  updateVideo = (video: any) => {
    this.props.videoActions.updateVideo(video);
    return Promise.resolve();
  };

  selectVideo = () => {
    window.parent.postMessage({ atomId: this.props.video.id }, '*');
  };

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  handleAssetClick = (e: React.MouseEvent<any, MouseEvent>) => {
    if (this.props.videoEditOpen) {
      e.preventDefault();
    }
  };

  renderPreview = () => {
    return <VideoPreview video={this.props.video || {}} />;
  };
  renderImages() {
    return (
      <VideoImages
        gridDomain={this.props.config.gridUrl}
        video={this.props.video || {}}
        updateVideo={this.updateVideo}
        saveAndUpdateVideo={this.saveAndUpdateVideo}
        videoEditOpen={this.props.videoEditOpen}
        updateErrors={this.props.formErrorActions.updateFormErrors}
        cropOptions={this.props.cropOptions}
      />
    );
  }

  renderDescription() {
    return (
      <div>
        <p className="video__images_heading">How are these images used?</p>
        <div>
          <table className="video__images_description_table">
            <thead>
              <tr>
                <th scope="row">Guardian Video Thumbnail Image</th>
                <th scope="row">Composer Trail Image</th>
                {this.props.video.platform !== 'Url' && (
                  <th scope="row">Youtube Video Thumbnail Image</th>
                )}
              </tr>
            </thead>
            <tbody>
              <tr>
                <td>
                  Used as the preview image for a video in articles and on video
                  pages.
                </td>
                <td>
                  Used as an article trail image when specified. (Otherwise Main
                  Image is used).
                </td>
                {this.props.video.platform !== 'Url' && (
                  <td>
                    Used on YouTube when specified. (Otherwise Main Image is
                    used).
                    <br />
                    The atom must be published for the override to take effect.
                    Changes can take up to fifteen minutes to apply.
                  </td>
                )}
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    );
  }

  renderPreviewAndImages() {
    const platform = VideoUtils.getPlatformFromAtom(this.props.video);
    const activeAsset = VideoUtils.getActiveAsset(this.props.video);
    // It shouldn't be possible for a youtube asset to have multiple versions but this isn't encoded in the types
    const youtubeAsset =
      platform === 'youtube' &&
      (Array.isArray(activeAsset) ? activeAsset[0] : activeAsset);

    return (
      <div className="video__detailbox">
        <div className="video__detailbox__header__container">
          <header className="video__detailbox__header">
            <div>
              <h3>Video Preview</h3>
              {platform === 'youtube' && (
                <div className="video__detailbox__header__format video__detailbox__header__format--youtube">
                  {this.iconMap['Youtube']}
                  <span>YouTube</span>
                </div>
              )}
              {this.props.video.videoPlayerFormat && (
                <div className="video__detailbox__header__format">
                  {/* eslint-disable-next-line @typescript-eslint/no-explicit-any */}
                  {(this.iconMap as any)[this.props.video.videoPlayerFormat]}
                  <span>
                    {
                      Object.values(videoCreateOptions)
                        .flat()
                        .find(
                          format =>
                            format.id === this.props.video.videoPlayerFormat
                        )?.title
                    }
                  </span>
                </div>
              )}
            </div>

            {youtubeAsset && (
              <p className="video-asset">
                <span className="video-asset-number">
                  Asset {youtubeAsset.version}:
                </span>
                <span>({youtubeAsset.id})</span>
              </p>
            )}
          </header>
          {/* @ts-expect-error TS(2339): Property 'asset-handle' does not exist on type 'JS... Remove this comment to see the full error message */}
          <asset-handle
            data-source="mam"
            data-source-type="video"
            data-thumbnail={this.props.video?.posterImage?.assets?.[0]?.file}
            data-external-url={
              platform === 'youtube' &&
              youtubeAsset &&
              getYouTubeEmbedUrl(youtubeAsset.id)
            }
            data-embeddable-url={window.location.href}
            // @ts-expect-error TS(2339): Property 'asset-handle' does not exist on type 'JS... Remove this comment to see the full error message
          ></asset-handle>
          <Link
            className={'button ' + (this.props.videoEditOpen ? 'disabled' : '')}
            to={`/videos/${this.props.video.id}/upload`}
            onClick={e => this.handleAssetClick(e)}
            data-tip="Edit Assets"
          >
            <Icon
              className={
                'icon__edit' +
                (this.props.videoEditOpen ? ' icon__edit__disabled' : '')
              }
              icon="edit"
            />
          </Link>
        </div>
        <div className="video-preview">
          {this.renderPreview()}
          {this.renderImages()}
          {this.renderDescription()}
        </div>
      </div>
    );
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  renderSelectBar(video: any) {
    const videoToSelect = isVideoPublished(this.props.video)
      ? this.props.publishedVideo
      : this.props.video;

    return (
      <VideoSelectBar
        video={videoToSelect}
        onSelectVideo={this.selectVideo}
        embeddedMode={this.props.config.embeddedMode}
      />
    );
  }

  saveInWorkflow() {
    const { video } = this.props;

    const {
      sections,
      status: {
        status,
        section,
        note,
        isTrackedInWorkflow,
        prodOffice,
        priority
      }
    } = this.props.workflow;

    const { getStatus, trackInWorkflow, updateWorkflowData } =
      this.props.workflowActions;

    const createWorkflowItem = () =>
      trackInWorkflow({
        video: video,
        // eslint-disable-next-line @typescript-eslint/no-explicit-any
        section: sections.find((_: { id: any }) => _.id === section),
        status: status,
        note: note,
        prodOffice: prodOffice,
        priority: priority
      });

    const updateWorkflowItem = () =>
      updateWorkflowData(this.props.workflow.status);

    const wfPromise = isTrackedInWorkflow
      ? updateWorkflowItem()
      : createWorkflowItem();

    return wfPromise.unwrap().then(() => getStatus(video));
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  updateEditingState({ key, editing }: any) {
    this.setState({ [key]: editing });
    this.props.videoActions.updateVideoEditState(editing);
  }

  formHasErrors = (formName: string) => {
    const errors = this.props.checkedFormFields[formName]
      ? this.props.checkedFormFields[formName]
      : {};

    return Object.keys(errors).some(field => {
      const value = errors[field];
      return value !== null;
    });
  };

  renderTabs() {
    const { videoEditOpen, video, usages, workflow, publishedVideo } =
      this.props;

    const { editingFurniture, editingYoutubeFurniture, editingWorkflow } =
      this.state;

    const furnitureDisabled =
      videoEditOpen && (editingYoutubeFurniture || editingWorkflow);
    const ytFurnitureDisabled =
      videoEditOpen && (editingFurniture || editingWorkflow);
    const workflowDisabled =
      videoEditOpen && (editingFurniture || editingYoutubeFurniture);

    return (
      <Tabs className="video__detailbox">
        <TabList>
          <FurnitureTab disabled={furnitureDisabled} />
          {video.platform !== 'Url' && (
            <YoutubeFurnitureTab disabled={ytFurnitureDisabled} />
          )}
          <WorkflowTab disabled={workflowDisabled} />
          <UsageTab disabled={videoEditOpen} />
          <TargetingTab disabled={videoEditOpen} />
          <ManagementTab disabled={videoEditOpen} />
          <IconikTab disabled={videoEditOpen} />
          <InstagramTab disabled={videoEditOpen} />
          <TikTokTab disabled={videoEditOpen} />
          <PlutoTab disabled={videoEditOpen} />
        </TabList>
        <FurnitureTabPanel
          editing={editingFurniture}
          onEdit={() =>
            this.updateEditingState({
              key: 'editingFurniture',
              editing: true
            })
          }
          onCancel={() => {
            this.updateEditingState({
              key: 'editingFurniture',
              editing: false
            });
            this.getVideo();
          }}
          onSave={() => {
            this.saveAndUpdateVideo(video)
              .then(() => {
                this.updateEditingState({
                  key: 'editingFurniture',
                  editing: false
                });
              })
              .catch(() => {
                // Keep editing state as true on save failure
                // Error handling is done in the saveVideo action
              });
          }}
          canSave={
            !this.formHasErrors(formNames.videoData) && !this.props.isSaving
          }
          canCancel={!this.props.isSaving}
          video={video}
          updateVideo={this.updateVideo}
          updateErrors={this.props.formErrorActions.updateFormErrors}
          updateWarnings={this.props.formErrorActions.updateFormWarnings}
          canonicalVideoPageExists={canonicalVideoPageExists(usages)}
        />
        {video.platform !== 'Url' && (
          <YoutubeFurnitureTabPanel
            editing={editingYoutubeFurniture}
            onEdit={() =>
              this.updateEditingState({
                key: 'editingYoutubeFurniture',
                editing: true
              })
            }
            onCancel={() => {
              this.updateEditingState({
                key: 'editingYoutubeFurniture',
                editing: false
              });
              this.getVideo();
            }}
            onSave={() => {
              this.saveAndUpdateVideo(video)
                .then(() => {
                  this.updateEditingState({
                    key: 'editingYoutubeFurniture',
                    editing: false
                  });
                })
                .catch(() => {
                  // Keep editing state as true on save failure
                  // Error handling is done in the saveVideo action
                });
            }}
            canSave={
              !this.formHasErrors(formNames.youtubeFurniture) &&
              !this.props.isSaving
            }
            canCancel={!this.props.isSaving}
            video={video}
            updateVideo={this.updateVideo}
            updateErrors={this.props.formErrorActions.updateFormErrors}
            updateWarnings={this.props.formErrorActions.updateFormWarnings}
          />
        )}
        <WorkflowTabPanel
          editing={editingWorkflow}
          onEdit={() =>
            this.updateEditingState({ key: 'editingWorkflow', editing: true })
          }
          onCancel={() => {
            this.updateEditingState({ key: 'editingWorkflow', editing: false });
            this.getWorkflowState();
          }}
          onSave={() => {
            this.saveInWorkflow()
              .then(() => {
                this.updateEditingState({
                  key: 'editingWorkflow',
                  editing: false
                });
              })
              .catch(() => {
                // Keep editing state as true on save failure
                // Error handling should be implemented in workflow actions
              });
          }}
          canSave={
            workflow.status.section &&
            workflow.status.status &&
            !this.props.isSaving
          }
          canCancel={!this.props.isSaving}
          video={video}
          isTrackedInWorkflow={workflow.status.isTrackedInWorkflow || false}
        />
        <UsageTabPanel
          video={video}
          publishedVideo={publishedVideo || {}}
          usages={usages || {}}
        />
        <TargetingTabPanel video={video} />
        <ManagementTabPanel video={video} updateVideo={this.updateVideo} />
        <IconikTabPanel video={video} />
        <InstagramTabPanel video={video} />
        <TikTokTabPanel video={video} />
        <PlutoTabPanel video={video} />
      </Tabs>
    );
  }

  render() {
    const video =
      this.props.video && this.props.params.id === this.props.video.id
        ? this.props.video
        : undefined;

    if (!video) {
      return <div className="container">Loading... </div>;
    }

    return (
      <div>
        {this.renderSelectBar(video)}
        {/* @ts-expect-error TS(2339): Property 'pinboard-preselect' does not exist on ty... Remove this comment to see the full error message */}
        <pinboard-preselect
          data-composer-id={getComposerId() ?? 'unknown'}
          data-tool="media-atom-maker"
          // @ts-expect-error TS(2339): Property 'pinboard-preselect' does not exist on ty... Remove this comment to see the full error message
        ></pinboard-preselect>

        <div className="video">
          <div className="video__main">
            <div className="video__row">
              {this.renderTabs()}
              {this.renderPreviewAndImages()}
            </div>
          </div>
        </div>
        <ReactTooltip />
      </div>
    );
  }
}

//REDUX CONNECTIONS
import { connect } from 'react-redux';
import { bindActionCreators, AnyAction, Dispatch } from 'redux';
import * as createVideo from '../../actions/VideoActions/createVideo';
import * as getPublishedVideo from '../../actions/VideoActions/getPublishedVideo';
import * as getVideo from '../../actions/VideoActions/getVideo';
import * as saveVideo from '../../actions/VideoActions/saveVideo';
import * as updateVideo from '../../actions/VideoActions/updateVideo';
import * as videoPageUpdate from '../../actions/VideoActions/videoPageUpdate';
import { getYouTubeEmbedUrl } from '../../components/utils/YouTubeEmbed';
import { videoCreateOptions } from '../../constants/videoCreateOptions';
import { updateFormErrors } from '../../slices/checkedFormFields';
import { updateVideoEditState } from '../../slices/editState';
import { updateFormWarnings } from '../../slices/formFieldsWarning';
import { fetchUsages } from '../../slices/usage';
import {
  selectIsSaving,
  selectPublishedVideo,
  selectVideo
} from '../../slices/video';
import {
  getStatus,
  trackInWorkflow,
  updateWorkflowData
} from '../../slices/workflow';
import { showWarning } from '../../slices/error';
import { getComposerId } from '../../util/getComposerData';

// eslint-disable-next-line @typescript-eslint/no-explicit-any
function mapStateToProps(state: any) {
  return {
    video: selectVideo(state),
    isSaving: selectIsSaving(state),
    config: state.config,
    usages: state.usage,
    publishedVideo: selectPublishedVideo(state),
    videoEditOpen: state.videoEditOpen,
    checkedFormFields: state.checkedFormFields,
    workflow: state.workflow,
    cropOptions: state.gridMetadata.cropOptions
  };
}

function mapDispatchToProps(dispatch: Dispatch<AnyAction>) {
  return {
    videoActions: bindActionCreators(
      {
        updateVideoEditState,
        fetchUsages,
        ...getVideo,
        ...saveVideo,
        ...createVideo,
        ...updateVideo,
        ...getPublishedVideo,
        ...videoPageUpdate
      },
      dispatch
    ),
    formErrorActions: bindActionCreators(
      { updateFormErrors, updateFormWarnings },
      dispatch
    ),
    workflowActions: bindActionCreators(
      { getStatus, trackInWorkflow, updateWorkflowData },
      dispatch
    ),
    warningActions: bindActionCreators({ showWarning }, dispatch)
  };
}

export default connect(mapStateToProps, mapDispatchToProps)(VideoDisplay);
