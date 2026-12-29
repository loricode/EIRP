#!/bin/bash
# Lo ejecuta la imagen de Oracle la primera vez que arranca. Cada servicio tiene su usuario, sin acceso cruzado.
sql() {
  sqlplus -s / as sysdba <<SQL
WHENEVER SQLERROR EXIT SQL.SQLCODE
ALTER SESSION SET CONTAINER = FREEPDB1;
$1
SQL
}

create_owner() {
  sql "CREATE USER $1 IDENTIFIED BY \"$2\" DEFAULT TABLESPACE users QUOTA UNLIMITED ON users;
GRANT CREATE SESSION, CREATE TABLE TO $1;"
}

create_owner ORDERS "$ORDERS_DB_PASSWORD"
create_owner FULFILLMENT "$FULFILLMENT_DB_PASSWORD"
# Las tablas con identidad necesitan una secuencia propia.
create_owner OPERATIONS_OWNER "$OPERATIONS_OWNER_DB_PASSWORD"
sql "GRANT CREATE SEQUENCE TO OPERATIONS_OWNER;"
# Con este funciona el servicio: solo recibe los permisos que concede la migración.
sql "CREATE USER OPERATIONS_APP IDENTIFIED BY \"$OPERATIONS_DB_PASSWORD\";
GRANT CREATE SESSION TO OPERATIONS_APP;"
