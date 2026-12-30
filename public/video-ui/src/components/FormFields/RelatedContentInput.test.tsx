import React from 'react';
import { render, screen, fireEvent } from '@testing-library/react';
import '@testing-library/jest-dom';
import RelatedContentInput, {
  validateRelatedContent
} from './RelatedContentInput';

const item = { url: 'https://www.theguardian.com/a', title: 'A' };

describe('RelatedContentInput', () => {
  it('adds an empty item', () => {
    const onUpdateField = jest.fn();
    render(
      <RelatedContentInput
        editable
        rawFieldValue={[item]}
        onUpdateField={onUpdateField}
      />
    );

    fireEvent.click(screen.getByText('Add related content'));

    expect(onUpdateField).toHaveBeenCalledWith([item, { url: '' }]);
  });

  it('edits and removes items, dropping empty titles', () => {
    const second = { url: 'https://example.com/b' };
    const onUpdateField = jest.fn();
    render(
      <RelatedContentInput
        editable
        rawFieldValue={[item, second]}
        onUpdateField={onUpdateField}
      />
    );

    fireEvent.change(screen.getByLabelText('Related content 1 title'), {
      target: { value: '' }
    });
    expect(onUpdateField).toHaveBeenLastCalledWith([{ url: item.url }, second]);

    fireEvent.click(screen.getByLabelText('Remove related content 1'));
    expect(onUpdateField).toHaveBeenLastCalledWith([second]);
  });

  it('shows links when not editable', () => {
    render(<RelatedContentInput rawFieldValue={[item]} />);

    expect(screen.getByRole('link', { name: 'A' })).toHaveAttribute(
      'href',
      item.url
    );
  });
});

describe('validateRelatedContent', () => {
  it('allows empty and valid http(s) lists', () => {
    expect(validateRelatedContent(undefined)).toBeNull();
    expect(validateRelatedContent([item])).toBeNull();
  });

  it('rejects blank or non-http URLs', () => {
    expect(validateRelatedContent([{ url: '' }])?.type).toBe('error');
    expect(validateRelatedContent([{ url: 'javascript:alert(1)' }])?.type).toBe(
      'error'
    );
  });
});
