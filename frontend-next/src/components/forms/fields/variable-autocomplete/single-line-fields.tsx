'use client';

import { Field, FieldDescription, FieldError, FieldLabel } from '@/components/ui/field';
import { Input } from '@/components/ui/input';
import * as React from 'react';
import { FieldHelpIcon } from './field-help-icon';
import type { FormFieldLike } from './field-types';
import { SuggestionDropdown } from './suggestion-dropdown';
import { useVariableAutocomplete } from './use-variable-autocomplete';
import type { VariableSuggestion } from './variable-autocomplete';

/** Single-line labeled field — used for the HTTP URL. */
export function VariableAutocompleteTextField({
  field,
  label,
  required,
  description,
  helpTooltip,
  placeholder,
  suggestions
}: {
  field: FormFieldLike;
  /** Omit (or pass `''`) to render no label at all — e.g. when a section header already labels the field. */
  label?: string;
  required?: boolean;
  description?: string;
  /** One-line syntax help shown via a small "(i)" icon next to the label instead of a `description` paragraph. */
  helpTooltip?: string;
  placeholder?: string;
  suggestions: VariableSuggestion[];
}) {
  const ref = React.useRef<HTMLInputElement>(null);
  const ac = useVariableAutocomplete(suggestions, ref);
  const isInvalid = field.state.meta.isTouched && field.state.meta.errors.length > 0;

  return (
    <Field data-invalid={isInvalid}>
      {label && (
        <FieldLabel htmlFor={field.name} className='flex items-center gap-1.5'>
          {label}
          {required && ' *'}
          {helpTooltip && <FieldHelpIcon tooltip={helpTooltip} />}
        </FieldLabel>
      )}
      <div className='relative'>
        <Input
          ref={ref}
          id={field.name}
          name={field.name}
          value={field.state.value}
          placeholder={placeholder}
          onBlur={() => {
            ac.close();
            field.handleBlur();
          }}
          onChange={(e) => {
            field.handleChange(e.target.value);
            ac.syncFromElement(e.target);
          }}
          onSelect={(e) => ac.syncFromElement(e.currentTarget)}
          onKeyDown={(e) => {
            const handled = ac.handleKeyDown(e, field.state.value, field.handleChange);
            if (handled && e.key === 'Enter') {
              ac.select(field.state.value, field.handleChange, ac.filtered[ac.activeIndex]);
            }
          }}
          aria-invalid={isInvalid}
          aria-describedby={isInvalid ? `${field.name}-error` : undefined}
        />
        {ac.open && (
          <SuggestionDropdown
            suggestions={ac.filtered}
            activeIndex={ac.activeIndex}
            anchorRect={ac.caretRect}
            onHover={ac.setActiveIndex}
            onPick={(s) => ac.select(field.state.value, field.handleChange, s)}
          />
        )}
      </div>
      {description && <FieldDescription>{description}</FieldDescription>}
      {isInvalid && <FieldError id={`${field.name}-error`} errors={field.state.meta.errors} />}
    </Field>
  );
}

/** Bare, label-less single-line input — used for the HTTP header key/value row cells, which render as a plain flex row rather than a labeled `Field`. */
export function VariableAutocompleteInlineInput({
  value,
  onChange,
  placeholder,
  suggestions
}: {
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  suggestions: VariableSuggestion[];
}) {
  const ref = React.useRef<HTMLInputElement>(null);
  const ac = useVariableAutocomplete(suggestions, ref);

  return (
    <div className='relative flex-1'>
      <input
        ref={ref}
        className='border-input flex h-9 w-full rounded-md border bg-transparent px-3 text-sm'
        placeholder={placeholder}
        value={value}
        onBlur={ac.close}
        onChange={(e) => {
          onChange(e.target.value);
          ac.syncFromElement(e.target);
        }}
        onSelect={(e) => ac.syncFromElement(e.currentTarget)}
        onKeyDown={(e) => {
          const handled = ac.handleKeyDown(e, value, onChange);
          if (handled && e.key === 'Enter') {
            ac.select(value, onChange, ac.filtered[ac.activeIndex]);
          }
        }}
      />
      {ac.open && (
        <SuggestionDropdown
          suggestions={ac.filtered}
          activeIndex={ac.activeIndex}
          anchorRect={ac.caretRect}
          onHover={ac.setActiveIndex}
          onPick={(s) => ac.select(value, onChange, s)}
        />
      )}
    </div>
  );
}
