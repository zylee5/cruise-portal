import { useState } from 'react';
import type { MealPeriod } from './diningModel';
import { mealLabel, mealPeriods } from './diningModel';
import type { EditorErrors, Section } from './menuModel';
import { dishCountLabel } from './menuModel';

/** Section and dish editor for library dish menus and the permanent menu (D-01). */
export function SectionsEditor({ sections, onChange, permanent = false, errors, disabled = false }: {
  sections: Section[]; onChange: (next: Section[]) => void; permanent?: boolean; errors: EditorErrors; disabled?: boolean;
}) {
  // Long menus start with only the first section open, as in the mock.
  const [open, setOpen] = useState<Set<number>>(() => new Set(sections.length > 2 ? [0] : sections.map((_, index) => index)));
  const update = (index: number, section: Section) => onChange(sections.map((item, i) => i === index ? section : item));
  const addSection = () => {
    onChange([...sections, { name: '', dishes: [{ name: '', description: '' }], ...(permanent ? { meals: [] as MealPeriod[] } : {}) }]);
    setOpen(previous => new Set([...previous, sections.length]));
    window.setTimeout(() => document.getElementById(`sec-${sections.length}`)?.focus(), 0);
  };
  return <>
    {errors.sections && <p className="field-error" id="sections">{errors.sections}</p>}
    {sections.map((section, s) => {
      const hasError = Object.keys(errors).some(key => key === `sec-${s}` || key.startsWith(`sec-${s}-`) || key.startsWith(`dish-${s}-`) || key.startsWith(`desc-${s}-`));
      if (!open.has(s) && !hasError) {
        return <div className="msec collapsed" key={s}><span className="cname">{section.name || 'Untitled section'}</span>
          <span className="ccount">{dishCountLabel(section.dishes.length)}</span>
          <button type="button" className="text-button" onClick={() => setOpen(previous => new Set([...previous, s]))}>Show{' '}<span className="sr-only">{section.name}</span></button></div>;
      }
      return <div className="msec" key={s}>
        <div className="msec-head">
          <div><label htmlFor={`sec-${s}`}>Section name</label>
            <input id={`sec-${s}`} value={section.name} disabled={disabled} aria-invalid={errors[`sec-${s}`] ? true : undefined}
              aria-describedby={errors[`sec-${s}`] ? `sec-${s}-error` : undefined}
              onChange={event => update(s, { ...section, name: event.target.value })} />
            {errors[`sec-${s}`] && <p className="field-error" id={`sec-${s}-error`}>{errors[`sec-${s}`]}</p>}</div>
          <button type="button" className="text-button" disabled={disabled} onClick={() => onChange(sections.filter((_, i) => i !== s))}>Remove section{' '}<span className="sr-only">{section.name}</span></button>
        </div>
        {permanent && <fieldset className="shown-at" aria-describedby={errors[`sec-${s}-meals`] ? `sec-${s}-meals-error` : undefined}>
          <legend className="shown-label">Shown at</legend>
          {mealPeriods.map(period => <label key={period}><input type="checkbox" disabled={disabled} checked={section.meals?.includes(period) ?? false}
            onChange={event => update(s, { ...section, meals: event.target.checked ? [...(section.meals ?? []), period].sort((a, b) => mealPeriods.indexOf(a) - mealPeriods.indexOf(b))
              : (section.meals ?? []).filter(item => item !== period) })} />{mealLabel(period)}</label>)}
          {errors[`sec-${s}-meals`] && <p className="field-error" id={`sec-${s}-meals-error`}>{errors[`sec-${s}-meals`]}</p>}
        </fieldset>}
        <div className="dish head" aria-hidden="true"><span /><span>Dish</span><span>Description</span><span /></div>
        {section.dishes.map((dish, d) => <div className="dish" key={d}>
          <span />
          <div><input id={`dish-${s}-${d}`} aria-label="Dish name" value={dish.name} disabled={disabled} aria-invalid={errors[`dish-${s}-${d}`] ? true : undefined}
            onChange={event => update(s, { ...section, dishes: section.dishes.map((item, i) => i === d ? { ...item, name: event.target.value } : item) })} />
            {errors[`dish-${s}-${d}`] && <p className="field-error">{errors[`dish-${s}-${d}`]}</p>}</div>
          <div><textarea id={`desc-${s}-${d}`} aria-label="Description" value={dish.description} disabled={disabled} aria-invalid={errors[`desc-${s}-${d}`] ? true : undefined}
            onChange={event => update(s, { ...section, dishes: section.dishes.map((item, i) => i === d ? { ...item, description: event.target.value } : item) })} />
            {errors[`desc-${s}-${d}`] && <p className="field-error">{errors[`desc-${s}-${d}`]}</p>}</div>
          <button type="button" className="text-button" disabled={disabled} onClick={() => update(s, { ...section, dishes: section.dishes.filter((_, i) => i !== d) })}>
            Remove{' '}<span className="sr-only">{dish.name || 'dish'}</span></button>
        </div>)}
        {errors[`sec-${s}-dishes`] && <p className="field-error">{errors[`sec-${s}-dishes`]}</p>}
        <div className="add-line"><button type="button" className="text-button" disabled={disabled} onClick={() => {
          update(s, { ...section, dishes: [...section.dishes, { name: '', description: '' }] });
          window.setTimeout(() => document.getElementById(`dish-${s}-${section.dishes.length}`)?.focus(), 0);
        }}>Add dish</button></div>
      </div>;
    })}
    <div className="add-line" style={{ border: 0 }}><button type="button" className="secondary compact" disabled={disabled} onClick={addSection}>Add section</button></div>
  </>;
}
