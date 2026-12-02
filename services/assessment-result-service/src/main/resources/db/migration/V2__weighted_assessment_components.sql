create table if not exists assessment_scheme_components (
    scheme_id uuid not null references assessment_schemes(scheme_id),
    component_name varchar(100) not null,
    weight numeric(6,3) not null,
    primary key (scheme_id, component_name),
    check (weight > 0 and weight <= 100)
);
