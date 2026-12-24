import React from 'react';
import _get from 'lodash/fp/get';
import _set from 'lodash/fp/set';
import validateField from '../../util/validateField';
import { getTextFromHtml } from '../../util/getTextFromHtml';
import FieldNotification from '../../constants/FieldNotification';
import { fieldsWithHtml } from '../../constants/fieldsWithHtml';
import RequiredForComposer from '../../constants/requiredForComposer';
import RequiredForDefaultVideo from '../../constants/requiredForDefaultVideo';
import type { Get, Paths } from 'type-fest';
import { ManagedFieldInjectedProps, WithNotification } from './types';

type FieldPathOf<Data extends object> = Extract<
  Paths<Data, { maxRecursionDepth: 5 }>,
  string
>;

type Props<
  Data extends object,
  FieldPath extends FieldPathOf<Data>,
  Value = Get<Data, FieldPath>
> = {
  fieldLocation: FieldPath;
  name: string;
  children?: React.ReactNode;
  // Injected by ManagedForm / ManagedSection
  data?: Data;
  updateData?: (data: Data) => Promise<unknown>;
  updateFormErrors?: (
    notification: FieldNotification | null,
    fieldLocation: FieldPath
  ) => void;
  updateWarnings?: (hasWarning: boolean, fieldLocation: FieldPath) => void;
  editable?: boolean;
  // Passed at the call site
  customValidation?: (
    value: Value | null | undefined
  ) => FieldNotification | null;
  isRequired?: boolean;
  isDesired?: boolean;
  disabled?: boolean;
  maxLength?: number;
  maxWordLength?: number;
  fieldDetails?: string;
  tagType?: string;
  inputPlaceholder?: string;
  tooltip?: string;
  derivedFrom?: string;
  updateSideEffects?: () => unknown;
};

type State = {
  fieldNotification: FieldNotification | null;
  touched: boolean;
};

export class ManagedField<
  Data extends object = Record<string, unknown>,
  FieldPath extends FieldPathOf<Data> = FieldPathOf<Data>,
  Value = Get<Data, FieldPath>
> extends React.Component<Props<Data, FieldPath, Value>, State> {
  placeholder = '';

  state: State = {
    fieldNotification: null,
    touched: false
  };

  componentDidMount() {
    const value = this.props.data
      ? (_get(this.props.fieldLocation, this.props.data) as Value | undefined)
      : null;
    this.checkErrorsAndWarnings(value);

    this.placeholder = 'No ' + this.props.name.split('(')[0];
  }

  checkErrorsAndWarnings(value: Value | null | undefined) {
    if (
      typeof value === 'string' &&
      value &&
      fieldsWithHtml.includes(this.props.fieldLocation)
    ) {
      value = getTextFromHtml(value) as Value;
    }

    const composerValidation = RequiredForComposer.fields.includes(
      this.props.fieldLocation
    );
    const defaultVideoValidation = RequiredForDefaultVideo.fields.includes(
      this.props.fieldLocation
    );

    const notification = validateField(
      value,
      this.props.isRequired,
      this.props.isDesired,
      this.props.customValidation,
      composerValidation,
      defaultVideoValidation,
      this.props.maxLength
    );

    if (this.props.updateFormErrors) {
      if (notification && notification.type === FieldNotification.error) {
        this.props.updateFormErrors(notification, this.props.fieldLocation);
      } else {
        this.props.updateFormErrors(null, this.props.fieldLocation);
      }
    }

    if (this.props.updateWarnings) {
      // despite its general function name "updateWarnings", this function "updateWarnings" updates
      // the slice "formFieldWarnings" in the store, which is used in the "Header" component to decide
      // whether a composer page can be created. It assumes that all warnings in the slice come from
      // composer related fields.
      if (
        notification &&
        notification.type === FieldNotification.warning &&
        composerValidation
      ) {
        this.props.updateWarnings(true, this.props.fieldLocation);
      } else {
        this.props.updateWarnings(false, this.props.fieldLocation);
      }
    }

    this.setState({
      fieldNotification: notification
    });
  }

  updateFn = (newValue: Value): Promise<unknown> => {
    this.setState({
      touched: true
    });

    this.checkErrorsAndWarnings(newValue);

    if (!this.props.updateData) {
      throw new Error(
        `ManagedField "${this.props.fieldLocation}" must be rendered inside a ManagedForm or ManagedSection`
      );
    }

    return this.props
      .updateData(
        _set(
          this.props.fieldLocation,
          newValue === '' ? null : newValue,
          this.props.data ?? ({} as Data)
        )
      )
      .then(() => {
        if (this.props.updateSideEffects) {
          return this.props.updateSideEffects();
        }
      });
  };

  getFieldValue(value: Value | undefined): Value | string {
    if (!this.props.editable && !value) {
      return this.placeholder;
    }

    if (!value) {
      return '';
    }

    return value;
  }

  hasError(props: WithNotification): boolean {
    return (
      !!props.notification &&
      props.notification.type === FieldNotification.error
    );
  }

  hasWarning(props: WithNotification): boolean {
    return (
      !!props.notification &&
      props.notification.type === FieldNotification.warning
    );
  }

  displayPlaceholder(placeholder: string, fieldValue: unknown): boolean {
    return !!placeholder && placeholder === fieldValue;
  }

  render() {
    let editable = this.props.editable;
    let className = 'form-element';

    if (this.props.disabled) {
      editable = false;
      className += ' form-element--hidden';
    }

    const rawFieldValue: Value | undefined = _get(
      this.props.fieldLocation,
      this.props.data
    );

    const injectedProps: ManagedFieldInjectedProps<Value> = {
      fieldName: this.props.name,
      fieldValue: this.getFieldValue(rawFieldValue),
      rawFieldValue,
      onUpdateField: this.updateFn,
      editable,
      maxLength: this.props.maxLength,
      notification: this.state.fieldNotification,
      placeholder: this.placeholder,
      touched: this.state.touched,
      fieldDetails: this.props.fieldDetails,
      hasError: this.hasError,
      hasWarning: this.hasWarning,
      displayPlaceholder: this.displayPlaceholder,
      derivedFrom: this.props.derivedFrom,
      maxWordLength: this.props.maxWordLength,
      tagType: this.props.tagType,
      inputPlaceholder: this.props.inputPlaceholder,
      tooltip: this.props.tooltip,
      fieldLocation: this.props.fieldLocation,
      updateSideEffects: this.props.updateSideEffects
    };

    const hydratedChildren = React.Children.map(this.props.children, child =>
      React.isValidElement<Partial<ManagedFieldInjectedProps<Value>>>(child)
        ? React.cloneElement(child, injectedProps)
        : child
    );
    return <div className={className}>{hydratedChildren}</div>;
  }
}
