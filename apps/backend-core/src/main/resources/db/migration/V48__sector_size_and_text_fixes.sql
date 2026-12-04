-- 1) Sector y tamaño de las organizaciones: se corrigen las variantes sin tildes o ñ, con otras
-- mayúsculas o con espacios en los extremos de los valores que ofrece el formulario (cargas por
-- API anteriores, p.ej. «Tecnologia» -> «Tecnología», «Pequena» -> «Pequeña»).
--
-- La comparación quita las marcas diacríticas (NFD) y las mayúsculas, igual que
-- OrganizationAttributes en el backend. Un valor que no coincide con ninguno de la lista no se
-- toca. Para encontrarlos después de migrar:
--   SELECT id, name, sector, size FROM prisma.organizations
--   WHERE sector NOT IN ('Público', 'Privado', 'Mixto', 'Tecnología', 'Financiero', 'Salud',
--                        'Educación', 'Otro')
--      OR size NOT IN ('Micro', 'Pequeña', 'Mediana', 'Grande');
WITH canonical (value, comparison_key) AS (
    VALUES ('Público', 'publico'),
           ('Privado', 'privado'),
           ('Mixto', 'mixto'),
           ('Tecnología', 'tecnologia'),
           ('Financiero', 'financiero'),
           ('Salud', 'salud'),
           ('Educación', 'educacion'),
           ('Otro', 'otro')
)
UPDATE prisma.organizations o
SET sector = c.value
FROM canonical c
WHERE lower(regexp_replace(
          normalize(btrim(o.sector, E' \t\r\n'), NFD), U&'[\0300-\036F]', '', 'g'
      )) = c.comparison_key
  AND o.sector <> c.value;

WITH canonical (value, comparison_key) AS (
    VALUES ('Micro', 'micro'),
           ('Pequeña', 'pequena'),
           ('Mediana', 'mediana'),
           ('Grande', 'grande')
)
UPDATE prisma.organizations o
SET size = c.value
FROM canonical c
WHERE lower(regexp_replace(
          normalize(btrim(o.size, E' \t\r\n'), NFD), U&'[\0300-\036F]', '', 'g'
      )) = c.comparison_key
  AND o.size <> c.value;

-- 2) Mensajes de indexado de evidencias que V43 guardó sin tildes (se ven en la pantalla de
-- Evidencias).
UPDATE prisma.evidence
   SET index_error = 'No se pudo indexar antes de esta versión: usá Reintentar.'
 WHERE index_error = 'No se pudo indexar antes de esta version: usa Reintentar.';
UPDATE prisma.evidence
   SET index_error = 'En cuarentena: se indexa cuando el análisis la libere.'
 WHERE index_error = 'En cuarentena: se indexa cuando el analisis la libere.';

-- 3) Redacción del catálogo MCU 5.0: errores de ortografía, tipeo y concordancia que vienen de
-- las planillas oficiales (docs/mcu-5.0). Cada fila se cambia solo si conserva exactamente el
-- texto anterior; V9 y las planillas no se tocan. Detalle en
-- docs/correcciones-redaccion-catalogo-mcu-5.0.md.
WITH fix (code, old_text, new_text) AS (VALUES
    ('GV.PO-02', 'La política de gestión de riesgos de ciberseguridad se revisa, actualiza,comunica y aplica para reflejar los cambios en los requisitos, las amenazas, la tecnología y la misión de la organización.',
     'La política de gestión de riesgos de ciberseguridad se revisa, actualiza, comunica y aplica para reflejar los cambios en los requisitos, las amenazas, la tecnología y la misión de la organización.'),
    ('GV.RR-02', 'Se establecen, comunican, comprenden y aplican las funciones,responsabilidades y autoridades relacionadas con la gestión de riesgos de ciberseguridad.',
     'Se establecen, comunican, comprenden y aplican las funciones, responsabilidades y autoridades relacionadas con la gestión de riesgos de ciberseguridad.'),
    ('ID.RA-07', 'Se gestionan los cambios y las excepciones, se evalúa su impacto en el riesgo,se registran y se realiza su seguimiento.',
     'Se gestionan los cambios y las excepciones, se evalúa su impacto en el riesgo, se registran y se realiza su seguimiento.'),
    ('PR.AA-01', 'La organización gestiona las identidades y credenciales de los usuarios,servicios y equipos autorizados.',
     'La organización gestiona las identidades y credenciales de los usuarios, servicios y equipos autorizados.')
)
UPDATE prisma.catalog_subcategories s
SET name = fix.new_text
FROM fix, prisma.catalog_categories c, prisma.catalog_functions f, prisma.catalog_versions v
WHERE s.code = fix.code AND s.name = fix.old_text
  AND c.id = s.category_id AND f.id = c.function_id AND v.id = f.version_id
  AND v.version = '5.0';

-- Copia del nombre de subcategoría en los resultados de madurez ya calculados. Las evaluaciones
-- aprobadas o archivadas son registros cerrados y conservan el texto con el que se cerraron.
WITH fix (code, old_text, new_text) AS (VALUES
    ('GV.PO-02', 'La política de gestión de riesgos de ciberseguridad se revisa, actualiza,comunica y aplica para reflejar los cambios en los requisitos, las amenazas, la tecnología y la misión de la organización.',
     'La política de gestión de riesgos de ciberseguridad se revisa, actualiza, comunica y aplica para reflejar los cambios en los requisitos, las amenazas, la tecnología y la misión de la organización.'),
    ('GV.RR-02', 'Se establecen, comunican, comprenden y aplican las funciones,responsabilidades y autoridades relacionadas con la gestión de riesgos de ciberseguridad.',
     'Se establecen, comunican, comprenden y aplican las funciones, responsabilidades y autoridades relacionadas con la gestión de riesgos de ciberseguridad.'),
    ('ID.RA-07', 'Se gestionan los cambios y las excepciones, se evalúa su impacto en el riesgo,se registran y se realiza su seguimiento.',
     'Se gestionan los cambios y las excepciones, se evalúa su impacto en el riesgo, se registran y se realiza su seguimiento.'),
    ('PR.AA-01', 'La organización gestiona las identidades y credenciales de los usuarios,servicios y equipos autorizados.',
     'La organización gestiona las identidades y credenciales de los usuarios, servicios y equipos autorizados.')
)
UPDATE prisma.maturity_results m
SET subcategory_name = fix.new_text
FROM fix, prisma.evaluations e
WHERE m.subcategory_name = fix.old_text
  AND e.id = m.evaluation_id AND e.catalog_version = '5.0'
  AND e.status NOT IN ('APPROVED', 'ARCHIVED');

WITH fix (code, old_text, new_text) AS (VALUES
    ('GH.3', 'Concientizar y formar en materia de seguridad de la información al personal que desempeñan funciones especializadas.',
     'Concientizar y formar en materia de seguridad de la información al personal que desempeña funciones especializadas.')
)
UPDATE prisma.catalog_requirements r
SET description = fix.new_text
FROM fix, prisma.catalog_versions v
WHERE r.code = fix.code AND r.description = fix.old_text
  AND v.id = r.version_id
  AND v.version = '5.0';

WITH fix (code, old_text, new_text) AS (VALUES
    ('PS.1-6', 'Los resultados de las revisiones de la política son documentados y comunicado al CSI.',
     'Los resultados de las revisiones de la política son documentados y comunicados al CSI.'),
    ('GR.2-4', 'El apetito de riesgo y la tolerancia al riesgo se ha definido formalmente por el negocio.',
     'El apetito de riesgo y la tolerancia al riesgo se han definido formalmente por el negocio.'),
    ('SC.6-2', 'Todo nuevo personal incorporado debe estar cubierto por cláusulas confidencialidad y no divulgación, ya sea en acuerdos, estatuto o normativa interna.',
     'Todo nuevo personal incorporado debe estar cubierto por cláusulas de confidencialidad y no divulgación, ya sea en acuerdos, estatuto o normativa interna.'),
    ('SC.13-8', 'Esta definida una política formal de seguridad de las comunicaciones.',
     'Está definida una política formal de seguridad de las comunicaciones.'),
    ('OR.6-8', 'Esta definida una política de control de acceso remoto.',
     'Está definida una política de control de acceso remoto.'),
    ('PD.3-5', 'Se mantienen registros de las eliminaciones o anonimizaciónes de datos personales, acorde al procedimiento.',
     'Se mantienen registros de las eliminaciones o anonimizaciones de datos personales, acorde al procedimiento.'),
    ('GR.4-7', 'Se cuenta con un procedimiento documentado sobre el uso de inteligencia de amenazas, abarcando como se recibe, filtra, analiza, clasifica y utiliza la información.',
     'Se cuenta con un procedimiento documentado sobre el uso de inteligencia de amenazas, abarcando cómo se recibe, filtra, analiza, clasifica y utiliza la información.'),
    ('GR.4-9', 'Se revisa periódicamente las fuentes confiables de inteligencia identificadas para validar su vigencia.',
     'Se revisan periódicamente las fuentes confiables de inteligencia identificadas para validar su vigencia.'),
    ('SF.4-2', 'Al recibir equipos nuevos se inspeccionan, y documenta el estado de los sellos o empaques de fábrica, registrando cualquier indicio de apertura o daño.',
     'Al recibir equipos nuevos se inspeccionan, y se documenta el estado de los sellos o empaques de fábrica, registrando cualquier indicio de apertura o daño.'),
    ('SF.4-7', 'Esta formalmente definida una política de seguridad del equipamiento que establece lineamientos para la protección física, manejo cuando esté los equipos estén sin supervisión, entre otros puntos.',
     'Está formalmente definida una política de seguridad del equipamiento que establece lineamientos para la protección física, manejo cuando los equipos estén sin supervisión, entre otros puntos.'),
    ('CA.5-5', 'La segregación de funciones abarca también los diferentes entornos de la organización, evitando que una persona realice actividades en más de un entorno al menos de que esté debidamente justificado y documentado.',
     'La segregación de funciones abarca también los diferentes entornos de la organización, evitando que una persona realice actividades en más de un entorno a menos que esté debidamente justificado y documentado.'),
    ('SC.12-7', 'Cuando corresponda según la clasificación de la información transmitida vía email, se utiliza cifrado a nivel de mensaje (por ejemplo, S/MIME o PGP, etc).',
     'Cuando corresponda según la clasificación de la información transmitida vía email, se utiliza cifrado a nivel de mensaje (por ejemplo, S/MIME o PGP, etc.).'),
    ('GA.5-2', 'Está difundida la importancia de la eliminación de medios de almacenamientos que ya no serán utilizados.',
     'Está difundida la importancia de la eliminación de medios de almacenamiento que ya no serán utilizados.'),
    ('SO.7-12', 'Se tiene en cuenta los requisitos de confidencialidad de la información y protección de la privacidad de los datos contenidos en los registros.',
     'Se tienen en cuenta los requisitos de confidencialidad de la información y protección de la privacidad de los datos contenidos en los registros.'),
    ('GI.2-3', 'Está definido cuando una serie de eventos o una notificación conforman un incidente.',
     'Está definido cuándo una serie de eventos o una notificación conforman un incidente.'),
    ('GI.2-4', 'Está definido cuando una serie de eventos o una notificación conforman un delito conforme la normativa vigente.',
     'Está definido cuándo una serie de eventos o una notificación conforman un delito conforme la normativa vigente.'),
    ('SF.3-1', 'Se monitorea de forma reactiva o esporádica los sistemas o servicios más críticos.',
     'Se monitorean de forma reactiva o esporádica los sistemas o servicios más críticos.'),
    ('SF.3-3', 'Se monitorea de forma automatizada los activos críticos del centro de procesamiento de datos, generando alertas ante la detección de problemas.',
     'Se monitorean de forma automatizada los activos críticos del centro de procesamiento de datos, generando alertas ante la detección de problemas.'),
    ('GI.3-2', 'Los incidentes de seguridad que involucre datos personales son reportados a la Unidad Reguladora y de Control de Datos Personales (URCDP), conforme a los plazos y requisitos establecidos por la normativa vigente.',
     'Los incidentes de seguridad que involucren datos personales son reportados a la Unidad Reguladora y de Control de Datos Personales (URCDP), conforme a los plazos y requisitos establecidos por la normativa vigente.'),
    ('GI.3-3', 'Los incidentes de seguridad que pueda corresponder a un delito son denunciados ante la Unidad de cibercrimen.',
     'Los incidentes de seguridad que puedan corresponder a un delito son denunciados ante la Unidad de cibercrimen.'),
    ('CO.4-2', 'Están identificados un conjunto de amenazas que podrían afectar la continuidad operativa.',
     'Está identificado un conjunto de amenazas que podrían afectar la continuidad operativa.'),
    ('CO.4-11', 'El resultado de las pruebas retroalimenta las lecciones aprendidas y sirven para la mejora continua de los planes y procedimientos.',
     'El resultado de las pruebas retroalimenta las lecciones aprendidas, que sirven para la mejora continua de los planes y procedimientos.'),
    ('PD.6-5', 'Están definidas y documentadas qué conductas constituyen violaciones al principio de reserva.',
     'Están definidas y documentadas las conductas que constituyen violaciones al principio de reserva.')
)
UPDATE prisma.catalog_controls ct
SET description = fix.new_text
FROM fix, prisma.catalog_requirements r, prisma.catalog_versions v
WHERE ct.code = fix.code AND ct.description = fix.old_text
  AND r.id = ct.requirement_id AND v.id = r.version_id
  AND v.version = '5.0';
