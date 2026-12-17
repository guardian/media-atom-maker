import VideosApi from '../../services/VideosApi';
import { showError } from '../../slices/error';
import { errorDetails } from '../../util/errorDetails';
import { AppDispatch } from '../../util/setupStore';
import { setVideoAndPublishedVideo, setPublishing } from '../../slices/video';

async function getErrorMessage(error: unknown): Promise<string> {
  if (typeof Response !== 'undefined' && error instanceof Response) {
    try {
      const body = await error.text();
      if (body) {
        return body;
      }
    } catch {
      // fall back to HTTP status summary if body cannot be read
    }
  }
  return errorDetails(error);
}

export function publishVideo(videoId: string) {
  return (dispatch: AppDispatch) => {
    dispatch(setPublishing(true));
    return VideosApi.publishVideo(videoId)
      .then(res => {
        dispatch(setVideoAndPublishedVideo(res));
      })
      .catch(async error => {
        const message = await getErrorMessage(error);
        dispatch(showError(message, error));
      });
  };
}
