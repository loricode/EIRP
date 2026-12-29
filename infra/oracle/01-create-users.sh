#!/bin/bash
# Lo ejecuta la imagen de Oracle la primera vez que arranca. Un usuario por servicio, sin acceso cruzado.
create_user() {
  sqlplus -s / as sysdba <<SQL
WHENEVER SQLERROR EXIT SQL.SQLCODE
ALTER SESSION SET CONTAINER = FREEPDB1;
CREATE USER $1 IDENTIFIED BY "$2" DEFAULT TABLESPACE users QUOTA UNLIMITED ON users;
GRANT CREATE SESSION, CREATE TABLE TO $1;
SQL
}

create_user ORDERS "$ORDERS_DB_PASSWORD" && create_user FULFILLMENT "$FULFILLMENT_DB_PASSWORD"
