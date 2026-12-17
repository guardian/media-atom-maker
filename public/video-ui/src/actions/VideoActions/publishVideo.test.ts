import { publishVideo } from './publishVideo';
import VideosApi from '../../services/VideosApi';
import { showError } from '../../slices/error';

jest.mock('../../services/VideosApi', () => ({
  __esModule: true,
  default: {
    publishVideo: jest.fn()
  }
}));

describe('publishVideo', () => {
  it('dispatches the response body message when publish fails with a Response', async () => {
    const errorMessage =
      'Failed to publish atom: You do not have permission to publish this video as public';
    const responseLike = {
      status: 403,
      statusText: 'Forbidden',
      url: '/api/atom/atom-123/publish',
      headers: { get: () => null },
      text: jest.fn().mockResolvedValue(errorMessage)
    };
    const origResponse = globalThis.Response;
    // jsdom does not define Response; stub it so instanceof Response matches
    globalThis.Response = function () {} as unknown as typeof Response;
    Object.setPrototypeOf(responseLike, globalThis.Response.prototype);

    (VideosApi.publishVideo as jest.Mock).mockRejectedValue(responseLike);
    const dispatch = jest.fn();

    try {
      await publishVideo('atom-123')(dispatch);
      expect(dispatch).toHaveBeenCalledWith(
        showError(errorMessage, responseLike)
      );
    } finally {
      globalThis.Response = origResponse;
    }
  });
});
