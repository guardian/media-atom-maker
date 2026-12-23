import { sanitizeHtml } from './RichTextField';

describe('sanitizeHtml', () => {
  it('preserves allowed formatting tags and safe links', () => {
    const input =
      '<p>Hello <strong>world</strong> <a href="https://example.com" target="_blank">link</a> <a href="mailto:test@example.com">mail</a></p>';
    expect(sanitizeHtml(input)).toBe(
      '<p>Hello <strong>world</strong> <a href="https://example.com">link</a> <a href="mailto:test@example.com">mail</a></p>'
    );
  });

  it('strips disallowed tags and event-handler attributes', () => {
    const input =
      '<p onclick="alert(1)">Safe</p><script>alert(1)</script><img src="x" onerror="alert(1)">';
    expect(sanitizeHtml(input)).toBe('<p>Safe</p>alert(1)');
  });

  it('removes unsafe link protocols', () => {
    const input = '<a href="javascript:alert(1)">click</a>';
    expect(sanitizeHtml(input)).toBe('<a>click</a>');
  });
});
