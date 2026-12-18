import { useEffect, useState } from 'react';
import { useDispatch } from 'react-redux';
import { showError } from '../../slices/error';
import { AppDispatch } from '../../util/setupStore';

type IconikAssetUnavailableReason = 'feature-disabled' | 'no-iconik-asset';

export function useFetchIconikAssetData<T>({
  atomId,
  fetchData,
  errorMessage
}: {
  atomId: string;
  fetchData: (atomId: string) => Promise<T>;
  errorMessage: string;
}) {
  const dispatch = useDispatch<AppDispatch>();
  const [isLoading, setIsLoading] = useState(true);
  const [unavailableReason, setUnavailableReason] =
    useState<IconikAssetUnavailableReason | null>(null);
  const [data, setData] = useState<T | null>(null);

  useEffect(() => {
    setIsLoading(true);
    setUnavailableReason(null);
    setData(null);

    fetchData(atomId)
      .then(data => {
        setData(data);
        setIsLoading(false);
      })
      .catch(e => {
        if (e instanceof Response && e.status === 503) {
          setUnavailableReason('feature-disabled');
        } else if (e instanceof Response && e.status === 404) {
          setUnavailableReason('no-iconik-asset');
        } else {
          dispatch(showError(errorMessage, e));
        }
        setIsLoading(false);
      });
  }, [atomId, fetchData, errorMessage, dispatch]);

  return { data, isLoading, unavailableReason };
}
