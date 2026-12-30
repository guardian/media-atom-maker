import React from 'react';
import Icon from '../Icon';
import FieldNotification from '../../constants/FieldNotification';
import type { RelatedContent } from '../../services/VideosApi';

type Props = {
  fieldName?: string;
  rawFieldValue?: RelatedContent[] | null;
  editable?: boolean;
  placeholder?: string;
  notification?: FieldNotification | null;
  onUpdateField?: (value: RelatedContent[]) => void;
};

export const isValidRelatedContentUrl = (url: string) => {
  try {
    const parsed = new URL(url.trim());
    return parsed.protocol === 'http:' || parsed.protocol === 'https:';
  } catch {
    return false;
  }
};

export const validateRelatedContent = (
  value: RelatedContent[] | null | undefined
) => {
  if (!value || value.every(item => isValidRelatedContentUrl(item.url))) {
    return null;
  }
  return new FieldNotification(
    'invalid',
    'Each related content item needs a valid http(s) URL',
    FieldNotification.error
  );
};

export default function RelatedContentInput({
  fieldName,
  rawFieldValue,
  editable,
  placeholder,
  notification,
  onUpdateField
}: Props) {
  const items = rawFieldValue ?? [];

  const update = (newItems: RelatedContent[]) => onUpdateField?.(newItems);

  const updateItem = (index: number, change: Partial<RelatedContent>) =>
    update(
      items.map((item, i) => {
        if (i !== index) return item;
        const updated = { ...item, ...change };
        if (!updated.title) delete updated.title;
        return updated;
      })
    );

  if (!editable) {
    return (
      <div>
        <p className="details-list__title">{fieldName}</p>
        {items.length === 0 ? (
          <p className="details-list__field details-list__empty">
            {placeholder}
          </p>
        ) : (
          <ul className="details-list__field related-content__list">
            {items.map((item, index) => (
              <li key={index}>
                <a href={item.url} target="_blank" rel="noopener noreferrer">
                  {item.title || item.url}
                </a>
              </li>
            ))}
          </ul>
        )}
      </div>
    );
  }

  const hasError = notification?.type === FieldNotification.error;

  return (
    <div className="form__row">
      <label className="form__label">{fieldName}</label>
      {items.map((item, index) => {
        const urlInvalid = !isValidRelatedContentUrl(item.url);
        return (
          <div key={index} className="related-content__item">
            <input
              className={
                'form__field related-content__url ' +
                (urlInvalid ? 'form__field--error' : '')
              }
              type="url"
              placeholder="https://www.theguardian.com/..."
              aria-label={`Related content ${index + 1} URL`}
              value={item.url}
              onChange={e => updateItem(index, { url: e.target.value })}
            />
            <input
              className="form__field related-content__title"
              type="text"
              placeholder="Title (optional)"
              aria-label={`Related content ${index + 1} title`}
              value={item.title ?? ''}
              onChange={e => updateItem(index, { title: e.target.value })}
            />
            <button
              type="button"
              className="button__secondary--cancel"
              aria-label={`Remove related content ${index + 1}`}
              onClick={() => update(items.filter((_, i) => i !== index))}
            >
              <Icon icon="delete" />
            </button>
          </div>
        );
      })}
      <button
        type="button"
        className="btn"
        onClick={() => update([...items, { url: '' }])}
      >
        <Icon icon="add" /> Add related content
      </button>
      {hasError && (
        <p className="form__message form__message--error">
          {notification?.message}
        </p>
      )}
    </div>
  );
}
