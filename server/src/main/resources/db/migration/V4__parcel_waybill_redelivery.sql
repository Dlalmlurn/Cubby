-- 已退回的运单允许再次到件登记为新包裹；在库和已出库记录仍按快递公司与单号唯一
DROP INDEX public.ux_parcel_waybill;
CREATE UNIQUE INDEX ux_parcel_waybill
    ON public.parcel (carrier_name, waybill_no)
    WHERE parcel_status IN (0, 2);
CREATE INDEX ix_parcel_waybill_history
    ON public.parcel (carrier_name, waybill_no, inbound_time DESC);
