import '@testing-library/jest-dom';
import { render, screen, waitFor } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import React from 'react';
import { Provider } from 'react-redux';
import { blankVideoData } from '../../constants/blankVideoData';
import { Video } from '../../services/VideosApi';
import { setupStore } from '../../util/setupStore';

jest.mock('../../services/IconikApi', () => ({
  __esModule: true,
  getIconikWorkingGroups: jest.fn().mockResolvedValue([]),
  getIconikCommissionsForWorkingGroup: jest.fn().mockResolvedValue([]),
  getIconikProjectsForCommission: jest.fn().mockResolvedValue([]),
  getIconikItemById: jest.fn().mockResolvedValue(undefined)
}));

const mockedSaveVideo = jest.fn();
jest.mock('../../actions/VideoActions/saveVideo', () => ({
  __esModule: true,
  saveVideo: (video: unknown) => {
    mockedSaveVideo(video);
    return async () => undefined;
  }
}));

jest.mock('../../actions/VideoActions/getVideo', () => ({
  __esModule: true,
  getVideo: () => async () => undefined
}));

import { IconikProjectPicker } from './IconikProjectPicker';

const videoWith = (projectId: string): Video => ({
  ...blankVideoData,
  id: 'atom-id',
  iconikData: {
    workingGroupId: 'working-group-id',
    commissionId: 'commission-id',
    projectId,
    masterPlaceholderId: 'placeholder-asset-id'
  }
});

const renderPicker = (video: Video) => {
  const store = setupStore();
  const ui = (v: Video) => (
    <Provider store={store}>
      <IconikProjectPicker video={v} />
    </Provider>
  );
  const { rerender } = render(ui(video));
  return { rerender: (v: Video) => rerender(ui(v)) };
};

describe('IconikProjectPicker', () => {
  beforeEach(() => {
    mockedSaveVideo.mockReset();
  });

  it('keeps the placeholder ID when a different project is saved', async () => {
    // The picker's selection is initialised from the first video, so a later
    // video with another saved project leaves 'selected-project-id' as an
    // unsaved edit.
    const { rerender } = renderPicker(videoWith('selected-project-id'));
    rerender(videoWith('saved-project-id'));

    await userEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(mockedSaveVideo).toHaveBeenCalledTimes(1));
    expect(mockedSaveVideo.mock.calls[0][0].iconikData).toEqual({
      workingGroupId: 'working-group-id',
      commissionId: 'commission-id',
      projectId: 'selected-project-id',
      masterPlaceholderId: 'placeholder-asset-id'
    });
  });

  it('keeps the placeholder ID when the project is removed', async () => {
    renderPicker(videoWith('saved-project-id'));

    await userEvent.click(screen.getByRole('button', { name: 'Remove' }));

    await waitFor(() => expect(mockedSaveVideo).toHaveBeenCalledTimes(1));
    expect(mockedSaveVideo.mock.calls[0][0].iconikData).toEqual({
      workingGroupId: undefined,
      commissionId: undefined,
      projectId: undefined,
      masterPlaceholderId: 'placeholder-asset-id'
    });
  });
});
