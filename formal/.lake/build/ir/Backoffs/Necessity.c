// Lean compiler output
// Module: Backoffs.Necessity
// Imports: public import Init public meta import Init
#include <lean/lean.h>
#if defined(__clang__)
#pragma clang diagnostic ignored "-Wunused-parameter"
#pragma clang diagnostic ignored "-Wunused-label"
#elif defined(__GNUC__) && !defined(__CLANG__)
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wunused-label"
#pragma GCC diagnostic ignored "-Wunused-but-set-variable"
#endif
#ifdef __cplusplus
extern "C" {
#endif
uint8_t lean_nat_dec_eq(lean_object*, lean_object*);
lean_object* lean_nat_sub(lean_object*, lean_object*);
lean_object* lean_nat_add(lean_object*, lean_object*);
lean_object* l_List_reverse___redArg(lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_body(lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_body___boxed(lean_object*, lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_cpsRel(lean_object*, lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_cpsRel___boxed(lean_object*, lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chain(lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chain___boxed(lean_object*, lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0(lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0___boxed(lean_object*, lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_chainSearch(lean_object*, lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chainSearch___boxed(lean_object*, lean_object*, lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_restAtC(lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_restAtC___boxed(lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_body(lean_object* v_x_1_, lean_object* v_x_2_){
_start:
{
lean_object* v___x_3_; uint8_t v___x_4_; 
v___x_3_ = lean_unsigned_to_nat(0u);
v___x_4_ = lean_nat_dec_eq(v_x_1_, v___x_3_);
if (v___x_4_ == 0)
{
return v___x_4_;
}
else
{
lean_object* v___x_5_; uint8_t v___x_6_; 
v___x_5_ = lean_unsigned_to_nat(1u);
v___x_6_ = lean_nat_dec_eq(v_x_2_, v___x_5_);
if (v___x_6_ == 0)
{
lean_object* v___x_7_; uint8_t v___x_8_; 
v___x_7_ = lean_unsigned_to_nat(2u);
v___x_8_ = lean_nat_dec_eq(v_x_2_, v___x_7_);
return v___x_8_;
}
else
{
return v___x_6_;
}
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_body___boxed(lean_object* v_x_9_, lean_object* v_x_10_){
_start:
{
uint8_t v_res_11_; lean_object* v_r_12_; 
v_res_11_ = lp_backoffs_Backoffs_body(v_x_9_, v_x_10_);
lean_dec(v_x_10_);
lean_dec(v_x_9_);
v_r_12_ = lean_box(v_res_11_);
return v_r_12_;
}
}
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_cpsRel(lean_object* v_rest_13_, lean_object* v_x_14_, lean_object* v_x_15_){
_start:
{
lean_object* v_zero_16_; uint8_t v_isZero_17_; 
v_zero_16_ = lean_unsigned_to_nat(0u);
v_isZero_17_ = lean_nat_dec_eq(v_x_14_, v_zero_16_);
if (v_isZero_17_ == 1)
{
uint8_t v___x_18_; 
lean_dec(v_x_15_);
lean_dec(v_x_14_);
lean_dec_ref(v_rest_13_);
v___x_18_ = 0;
return v___x_18_;
}
else
{
lean_object* v___x_19_; uint8_t v___x_20_; 
lean_inc_ref(v_rest_13_);
lean_inc(v_x_15_);
v___x_19_ = lean_apply_1(v_rest_13_, v_x_15_);
v___x_20_ = lean_unbox(v___x_19_);
if (v___x_20_ == 0)
{
lean_object* v_one_21_; lean_object* v_n_22_; uint8_t v___x_28_; 
v_one_21_ = lean_unsigned_to_nat(1u);
v_n_22_ = lean_nat_sub(v_x_14_, v_one_21_);
lean_dec(v_x_14_);
v___x_28_ = lp_backoffs_Backoffs_body(v_x_15_, v_one_21_);
if (v___x_28_ == 0)
{
goto v___jp_23_;
}
else
{
lean_object* v___x_29_; uint8_t v___x_30_; 
v___x_29_ = lean_nat_add(v_x_15_, v_one_21_);
lean_inc(v_n_22_);
lean_inc_ref(v_rest_13_);
v___x_30_ = lp_backoffs_Backoffs_cpsRel(v_rest_13_, v_n_22_, v___x_29_);
if (v___x_30_ == 0)
{
goto v___jp_23_;
}
else
{
lean_dec(v_n_22_);
lean_dec(v_x_15_);
lean_dec_ref(v_rest_13_);
return v___x_30_;
}
}
v___jp_23_:
{
lean_object* v___x_24_; uint8_t v___x_25_; 
v___x_24_ = lean_unsigned_to_nat(2u);
v___x_25_ = lp_backoffs_Backoffs_body(v_x_15_, v___x_24_);
if (v___x_25_ == 0)
{
lean_dec(v_n_22_);
lean_dec(v_x_15_);
lean_dec_ref(v_rest_13_);
return v___x_25_;
}
else
{
lean_object* v___x_26_; 
v___x_26_ = lean_nat_add(v_x_15_, v___x_24_);
lean_dec(v_x_15_);
v_x_14_ = v_n_22_;
v_x_15_ = v___x_26_;
goto _start;
}
}
}
else
{
uint8_t v___x_31_; 
lean_dec(v_x_15_);
lean_dec(v_x_14_);
lean_dec_ref(v_rest_13_);
v___x_31_ = lean_unbox(v___x_19_);
return v___x_31_;
}
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_cpsRel___boxed(lean_object* v_rest_32_, lean_object* v_x_33_, lean_object* v_x_34_){
_start:
{
uint8_t v_res_35_; lean_object* v_r_36_; 
v_res_35_ = lp_backoffs_Backoffs_cpsRel(v_rest_32_, v_x_33_, v_x_34_);
v_r_36_ = lean_box(v_res_35_);
return v_r_36_;
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chain(lean_object* v_x_37_, lean_object* v_x_38_){
_start:
{
lean_object* v_zero_39_; uint8_t v_isZero_40_; 
v_zero_39_ = lean_unsigned_to_nat(0u);
v_isZero_40_ = lean_nat_dec_eq(v_x_37_, v_zero_39_);
if (v_isZero_40_ == 1)
{
lean_object* v___x_41_; 
lean_dec(v_x_38_);
v___x_41_ = lean_box(0);
return v___x_41_;
}
else
{
lean_object* v___x_42_; uint8_t v___x_43_; 
v___x_42_ = lean_unsigned_to_nat(1u);
v___x_43_ = lp_backoffs_Backoffs_body(v_x_38_, v___x_42_);
if (v___x_43_ == 0)
{
lean_object* v___x_44_; lean_object* v___x_45_; 
v___x_44_ = lean_box(0);
v___x_45_ = lean_alloc_ctor(1, 2, 0);
lean_ctor_set(v___x_45_, 0, v_x_38_);
lean_ctor_set(v___x_45_, 1, v___x_44_);
return v___x_45_;
}
else
{
lean_object* v_n_46_; lean_object* v___x_47_; lean_object* v___x_48_; lean_object* v___x_49_; 
v_n_46_ = lean_nat_sub(v_x_37_, v___x_42_);
v___x_47_ = lean_nat_add(v_x_38_, v___x_42_);
v___x_48_ = lp_backoffs_Backoffs_chain(v_n_46_, v___x_47_);
lean_dec(v_n_46_);
v___x_49_ = lean_alloc_ctor(1, 2, 0);
lean_ctor_set(v___x_49_, 0, v_x_38_);
lean_ctor_set(v___x_49_, 1, v___x_48_);
return v___x_49_;
}
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chain___boxed(lean_object* v_x_50_, lean_object* v_x_51_){
_start:
{
lean_object* v_res_52_; 
v_res_52_ = lp_backoffs_Backoffs_chain(v_x_50_, v_x_51_);
lean_dec(v_x_50_);
return v_res_52_;
}
}
LEAN_EXPORT uint8_t lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0(lean_object* v_rest_53_, lean_object* v_x_54_){
_start:
{
if (lean_obj_tag(v_x_54_) == 0)
{
uint8_t v___x_55_; 
lean_dec_ref(v_rest_53_);
v___x_55_ = 0;
return v___x_55_;
}
else
{
lean_object* v_head_56_; lean_object* v_tail_57_; lean_object* v___x_58_; uint8_t v___x_59_; 
v_head_56_ = lean_ctor_get(v_x_54_, 0);
lean_inc(v_head_56_);
v_tail_57_ = lean_ctor_get(v_x_54_, 1);
lean_inc(v_tail_57_);
lean_dec_ref_known(v_x_54_, 2);
lean_inc_ref(v_rest_53_);
v___x_58_ = lean_apply_1(v_rest_53_, v_head_56_);
v___x_59_ = lean_unbox(v___x_58_);
if (v___x_59_ == 0)
{
v_x_54_ = v_tail_57_;
goto _start;
}
else
{
uint8_t v___x_61_; 
lean_dec(v_tail_57_);
lean_dec_ref(v_rest_53_);
v___x_61_ = lean_unbox(v___x_58_);
return v___x_61_;
}
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0___boxed(lean_object* v_rest_62_, lean_object* v_x_63_){
_start:
{
uint8_t v_res_64_; lean_object* v_r_65_; 
v_res_64_ = lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0(v_rest_62_, v_x_63_);
v_r_65_ = lean_box(v_res_64_);
return v_r_65_;
}
}
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_chainSearch(lean_object* v_rest_66_, lean_object* v_fuel_67_, lean_object* v_p_68_){
_start:
{
lean_object* v___x_69_; lean_object* v___x_70_; uint8_t v___x_71_; 
v___x_69_ = lp_backoffs_Backoffs_chain(v_fuel_67_, v_p_68_);
v___x_70_ = l_List_reverse___redArg(v___x_69_);
v___x_71_ = lp_backoffs_List_any___at___00Backoffs_chainSearch_spec__0(v_rest_66_, v___x_70_);
return v___x_71_;
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_chainSearch___boxed(lean_object* v_rest_72_, lean_object* v_fuel_73_, lean_object* v_p_74_){
_start:
{
uint8_t v_res_75_; lean_object* v_r_76_; 
v_res_75_ = lp_backoffs_Backoffs_chainSearch(v_rest_72_, v_fuel_73_, v_p_74_);
lean_dec(v_fuel_73_);
v_r_76_ = lean_box(v_res_75_);
return v_r_76_;
}
}
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_restAtC(lean_object* v_q_77_){
_start:
{
lean_object* v___x_78_; uint8_t v___x_79_; 
v___x_78_ = lean_unsigned_to_nat(2u);
v___x_79_ = lean_nat_dec_eq(v_q_77_, v___x_78_);
return v___x_79_;
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_restAtC___boxed(lean_object* v_q_80_){
_start:
{
uint8_t v_res_81_; lean_object* v_r_82_; 
v_res_81_ = lp_backoffs_Backoffs_restAtC(v_q_80_);
lean_dec(v_q_80_);
v_r_82_ = lean_box(v_res_81_);
return v_r_82_;
}
}
lean_object* initialize_Init(uint8_t builtin);
lean_object* initialize_Init(uint8_t builtin);
void lean_initialize_runtime_module();
static bool _G_initialized = false;
LEAN_EXPORT lean_object* initialize_backoffs_Backoffs_Necessity(uint8_t builtin) {
lean_object * res;
if (_G_initialized) return lean_io_result_mk_ok(lean_box(0));
_G_initialized = true;
lean_initialize_runtime_module();
res = initialize_Init(builtin);
if (lean_io_result_is_error(res)) return res;
lean_dec_ref(res);
res = initialize_Init(builtin);
if (lean_io_result_is_error(res)) return res;
lean_dec_ref(res);
return lean_io_result_mk_ok(lean_box(0));
}
#ifdef __cplusplus
}
#endif
