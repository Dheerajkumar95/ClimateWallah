import type {CellDefinition, Cells, CellValue, EnergyBill, FieldGroup, FormSection, Period} from '@/types/energy';
import React, {useState} from 'react';
import {Plus, Trash2} from 'lucide-react';
import {ask} from '@/theme/ask';
import {TableScroll} from '@/theme/TableScroll';
import {hasValue, calculatedLabel, monthLabel} from './energyUi';

function CellInput({definition, value, onChange, readOnly, ariaLabel}: {definition?: CellDefinition; value: CellValue; onChange: (value: string) => void; readOnly?: boolean; ariaLabel?: string}) {
  const def = definition || {};
  const type = def.type || 'text';
  const options = def.options || [];
  if (readOnly) return <span className="ea-read-value">{hasValue(value) ? String(value) : 'Not provided'}</span>;
  if (options.length) return <select aria-label={ariaLabel || def.label} value={(value ?? '') as string | number} onChange={e => onChange(e.target.value)}>
    <option value="">Select…</option>{options.map(option => {
      const item = typeof option === 'object' ? option : {value: option, label: option};
      return <option key={item.value} value={item.value}>{item.label}</option>;
    })}
  </select>;
  if (type === 'textarea') return <textarea aria-label={ariaLabel || def.label} value={(value ?? '') as string | number} maxLength={def.max_length || 2000} onChange={e => onChange(e.target.value)}/>;
  const numeric = ['number', 'integer', 'decimal', 'percent', 'fraction'].includes(type);
  return <input aria-label={ariaLabel || def.label} type={numeric ? 'number' : ['date', 'time', 'month', 'email'].includes(type) ? type : 'text'}
    inputMode={numeric ? 'decimal' : undefined} step={type === 'integer' || def.integer ? '1' : numeric ? 'any' : undefined}
    min={def.min} max={def.max} maxLength={numeric ? undefined : (def.max_length || 2000)}
    value={(value ?? '') as string | number} placeholder={def.placeholder || ''} onChange={e => onChange(e.target.value)}/>;
}

function TableGroup({group, section, cells, calculated, onChange, readOnly}: {group: FieldGroup; section: FormSection; cells: Cells; calculated?: Cells; onChange: (updates: Cells) => void; readOnly?: boolean}) {
  const start = Number(group.row_start);
  const end = Number(group.row_end);
  const initial = Number(group.initial_rows || 1);
  const used = Object.keys(cells).filter(key => hasValue(cells[key])).map(key => Number(key.replace(/[A-Z]/g, ''))).filter(row => row >= start && row <= end);
  const populated = Math.max(start + initial - 1, ...used);
  const [shownEnd, setShownEnd] = useState(Math.min(end, populated));
  const last = group.fixed_rows || readOnly ? (group.fixed_rows ? end : Math.min(end, populated)) : Math.max(shownEnd, Math.min(end, populated));
  const rows = Array.from({length: Math.max(0, last - start + 1)}, (_, i) => i + start);
  // More columns than the page can show side by side: every row gets its own card.
  const wide = (group.columns || []).length > 5;
  const editable = (row: number) => (group.columns || []).some(column => section.cells?.[`${column.key}${row}`]);
  const clearRow = async (row: number) => {
    if (!await ask({title: 'Clear this row?', message: `The values in row ${row - start + 1} will be removed from this section.`, action: 'Clear row', danger: true})) return;
    const updates: Cells = {};
    (group.columns || []).forEach(column => {const coord = `${column.key}${row}`; if (section.cells?.[coord]) updates[coord] = '';});
    onChange(updates);
  };
  return <div className="ea-table-group">
    <TableScroll cards={wide} className="ea-table-scroll" label={`${group.title || section.title} data table`}>
      <table><thead><tr>{(group.columns || []).map(column => <th key={column.key} scope="col">{column.label}</th>)}{!readOnly && !group.fixed_rows && <th scope="col">Actions</th>}</tr></thead>
        <tbody>{rows.map(row => <tr key={row}>{(group.columns || []).map(column => {
          const coordinate = `${column.key}${row}`;
          const definition = section.cells?.[coordinate];
          const isCalculated = section.calculated_cells?.[coordinate];
          const fixed = section.fixed_cells?.[coordinate];
          return <td key={coordinate}>{definition?.bill_derived || definition?.computed ? <span className="ea-calculated" title="From the confirmed monthly bill">{calculatedLabel(calculated?.[coordinate])}</span> : definition ? <CellInput definition={definition} value={cells[coordinate]} readOnly={readOnly}
            ariaLabel={`${group.title || section.title}, row ${row - start + 1}, ${column.label}`}
            onChange={value => onChange({[coordinate]: value})}/>
            : isCalculated ? <span className="ea-calculated" title="Calculated from saved inputs">{calculatedLabel(calculated?.[coordinate])}</span>
            : <span>{fixed ?? ''}</span>}</td>;
        })}{!readOnly && !group.fixed_rows && <td><button type="button" className="ea-icon-button" aria-label={`Clear row ${row - start + 1}`} disabled={!editable(row)} onClick={() => clearRow(row)}><Trash2 size={16}/></button></td>}</tr>)}</tbody>
      </table>
    </TableScroll>
    <div className="ea-table-footer"><span>Calculations update when you save.</span>
      {!readOnly && !group.fixed_rows && last < end && <button type="button" onClick={() => setShownEnd(last + 1)}><Plus size={15}/> Add row</button>}
    </div>
  </div>;
}

export default function EnergyFormFields({section, cells = {}, calculated = {}, onChange = () => {}, readOnly = false, periods = [], bills = []}: {section: FormSection; cells: Cells; calculated?: Cells; onChange?: (updates: Cells) => void; readOnly?: boolean; periods?: Period[]; bills?: EnergyBill[]}) {
  if (section.id === '11_Energy_Bills' && periods.length) {
    section = {...section, fixed_cells: {...section.fixed_cells}};
    calculated = {...calculated};
    periods.forEach((month, index) => {
      const row = index + 5;
      section.fixed_cells![`A${row}`] = monthLabel(month);
      const data = bills.find(bill => bill.month === month && bill.confirmed)?.data;
      calculated[`C${row}`] = data?.kwh ?? null; calculated[`D${row}`] = data?.demand_unit === 'kVA' ? data.recorded_demand : null; calculated[`E${row}`] = data?.pf ?? null; calculated[`F${row}`] = data?.payable ?? null;
    });
  }
  return <div className="ea-form-groups">{(section.groups || []).map(group => <section className="ea-form-group" key={group.id}>
    {group.title && <div className="ea-group-heading"><h3>{group.title}</h3>{group.description && <p>{group.description}</p>}</div>}
    {group.type === 'table'
      ? <TableGroup key={`${section.id}-${group.id}`} group={group} section={section} cells={cells} calculated={calculated} onChange={onChange} readOnly={readOnly}/>
      : <div className="ea-field-grid">{(group.fields || []).map(field => {
        const definition = {...section.cells?.[field.cell], ...field};
        const computed = definition.computed || !!section.calculated_cells?.[field.cell];
        return <div className="ea-field" key={field.cell}>
          <label><span>{definition.label}{definition.required && !readOnly && <span className="ea-required"> *</span>}{definition.unit && !['text', 'list'].includes(definition.unit) && <span className="ea-unit"> ({definition.unit})</span>}</span>
            {computed ? <output className="ea-calculated">{hasValue(calculated[field.cell]) ? calculatedLabel(calculated[field.cell]) : 'Available after saving inputs'}</output>
              : <CellInput definition={definition} value={cells[field.cell]} readOnly={readOnly} onChange={value => onChange({[field.cell]: value})}/>}</label>
          {definition.guidance && <p className="ea-field-help">{definition.guidance}</p>}
          {definition.source_cell && <label className="ea-source-label">Source / remarks
            <CellInput definition={{label: `${definition.label}: source or remarks`}} value={cells[definition.source_cell]} readOnly={readOnly} onChange={value => onChange({[definition.source_cell!]: value})}/>
          </label>}
        </div>;
      })}</div>}
  </section>)}</div>;
}
