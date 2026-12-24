/**
 * @fileoverview A temporary file for type definitions for props used in ManagedForm before we move this over fully to TypeScript.
 */

import FieldNotification from '../../constants/FieldNotification';

export type WithNotification = { notification: FieldNotification | null };

/**
 * Props that ManagedField injects into its child form field via React.cloneElement.
 * They are not passed at the JSX call site, so form fields should treat them as optional.
 */
export type ManagedFieldInjectedProps<Value = unknown> = {
  fieldName: string;
  fieldLocation: string;
  /** The raw value, or the placeholder / '' when the value is empty */
  fieldValue: Value | string;
  rawFieldValue: Value | undefined;
  onUpdateField: (value: Value) => Promise<unknown>;
  editable?: boolean;
  maxLength?: number;
  maxWordLength?: number;
  notification: FieldNotification | null;
  placeholder: string;
  touched: boolean;
  fieldDetails?: string;
  hasError: (props: WithNotification) => boolean;
  hasWarning: (props: WithNotification) => boolean;
  displayPlaceholder: (placeholder: string, fieldValue: unknown) => boolean;
  derivedFrom?: string;
  tagType?: string;
  inputPlaceholder?: string;
  tooltip?: string;
  updateSideEffects?: () => unknown;
};

// @TODO: More strictly type errors object when moving ManagedForm to ts
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type UpdateErrors = (errors: Record<string, any>) => void;
export type UpdateWarnings = (warnings: Record<string, boolean>) => void;
