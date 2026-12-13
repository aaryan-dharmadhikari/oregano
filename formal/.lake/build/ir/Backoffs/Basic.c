// Lean compiler output
// Module: Backoffs.Basic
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
lean_object* lean_nat_add(lean_object*, lean_object*);
lean_object* lean_nat_sub(lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_Body_step(lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_iter(lean_object*, lean_object*, lean_object*);
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_cps(lean_object*, lean_object*, lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_cps___boxed(lean_object*, lean_object*, lean_object*, lean_object*);
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_Body_step(lean_object* v_B_1_, lean_object* v_p_2_){
_start:
{
lean_object* v_w_3_; lean_object* v_ok_4_; lean_object* v___x_5_; uint8_t v___x_6_; 
v_w_3_ = lean_ctor_get(v_B_1_, 0);
lean_inc(v_w_3_);
v_ok_4_ = lean_ctor_get(v_B_1_, 1);
lean_inc_ref(v_ok_4_);
lean_dec_ref(v_B_1_);
lean_inc(v_p_2_);
v___x_5_ = lean_apply_1(v_ok_4_, v_p_2_);
v___x_6_ = lean_unbox(v___x_5_);
if (v___x_6_ == 0)
{
lean_object* v___x_7_; 
lean_dec(v_w_3_);
lean_dec(v_p_2_);
v___x_7_ = lean_box(0);
return v___x_7_;
}
else
{
lean_object* v___x_8_; lean_object* v___x_9_; 
v___x_8_ = lean_nat_add(v_p_2_, v_w_3_);
lean_dec(v_w_3_);
lean_dec(v_p_2_);
v___x_9_ = lean_alloc_ctor(1, 1, 0);
lean_ctor_set(v___x_9_, 0, v___x_8_);
return v___x_9_;
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_iter(lean_object* v_B_10_, lean_object* v_x_11_, lean_object* v_x_12_){
_start:
{
lean_object* v_zero_13_; uint8_t v_isZero_14_; 
v_zero_13_ = lean_unsigned_to_nat(0u);
v_isZero_14_ = lean_nat_dec_eq(v_x_11_, v_zero_13_);
if (v_isZero_14_ == 1)
{
lean_object* v___x_15_; 
lean_dec(v_x_11_);
lean_dec_ref(v_B_10_);
v___x_15_ = lean_alloc_ctor(1, 1, 0);
lean_ctor_set(v___x_15_, 0, v_x_12_);
return v___x_15_;
}
else
{
lean_object* v___x_16_; 
lean_inc_ref(v_B_10_);
v___x_16_ = lp_backoffs_Backoffs_Body_step(v_B_10_, v_x_12_);
if (lean_obj_tag(v___x_16_) == 0)
{
lean_dec(v_x_11_);
lean_dec_ref(v_B_10_);
return v___x_16_;
}
else
{
lean_object* v_val_17_; lean_object* v_one_18_; lean_object* v_n_19_; 
v_val_17_ = lean_ctor_get(v___x_16_, 0);
lean_inc(v_val_17_);
lean_dec_ref_known(v___x_16_, 1);
v_one_18_ = lean_unsigned_to_nat(1u);
v_n_19_ = lean_nat_sub(v_x_11_, v_one_18_);
lean_dec(v_x_11_);
v_x_11_ = v_n_19_;
v_x_12_ = v_val_17_;
goto _start;
}
}
}
}
LEAN_EXPORT uint8_t lp_backoffs_Backoffs_cps(lean_object* v_B_21_, lean_object* v_rest_22_, lean_object* v_x_23_, lean_object* v_x_24_){
_start:
{
lean_object* v_zero_25_; uint8_t v_isZero_26_; 
v_zero_25_ = lean_unsigned_to_nat(0u);
v_isZero_26_ = lean_nat_dec_eq(v_x_23_, v_zero_25_);
if (v_isZero_26_ == 1)
{
lean_object* v___x_27_; uint8_t v___x_28_; 
lean_dec_ref(v_B_21_);
v___x_27_ = lean_apply_1(v_rest_22_, v_x_24_);
v___x_28_ = lean_unbox(v___x_27_);
return v___x_28_;
}
else
{
lean_object* v___x_29_; 
lean_inc(v_x_24_);
lean_inc_ref(v_B_21_);
v___x_29_ = lp_backoffs_Backoffs_Body_step(v_B_21_, v_x_24_);
if (lean_obj_tag(v___x_29_) == 0)
{
lean_object* v___x_30_; uint8_t v___x_31_; 
lean_dec_ref(v_B_21_);
v___x_30_ = lean_apply_1(v_rest_22_, v_x_24_);
v___x_31_ = lean_unbox(v___x_30_);
return v___x_31_;
}
else
{
lean_object* v_val_32_; lean_object* v_one_33_; lean_object* v_n_34_; uint8_t v___x_35_; 
v_val_32_ = lean_ctor_get(v___x_29_, 0);
lean_inc(v_val_32_);
lean_dec_ref_known(v___x_29_, 1);
v_one_33_ = lean_unsigned_to_nat(1u);
v_n_34_ = lean_nat_sub(v_x_23_, v_one_33_);
lean_inc_ref(v_rest_22_);
v___x_35_ = lp_backoffs_Backoffs_cps(v_B_21_, v_rest_22_, v_n_34_, v_val_32_);
lean_dec(v_n_34_);
if (v___x_35_ == 0)
{
lean_object* v___x_36_; uint8_t v___x_37_; 
v___x_36_ = lean_apply_1(v_rest_22_, v_x_24_);
v___x_37_ = lean_unbox(v___x_36_);
return v___x_37_;
}
else
{
lean_dec(v_x_24_);
lean_dec_ref(v_rest_22_);
return v___x_35_;
}
}
}
}
}
LEAN_EXPORT lean_object* lp_backoffs_Backoffs_cps___boxed(lean_object* v_B_38_, lean_object* v_rest_39_, lean_object* v_x_40_, lean_object* v_x_41_){
_start:
{
uint8_t v_res_42_; lean_object* v_r_43_; 
v_res_42_ = lp_backoffs_Backoffs_cps(v_B_38_, v_rest_39_, v_x_40_, v_x_41_);
lean_dec(v_x_40_);
v_r_43_ = lean_box(v_res_42_);
return v_r_43_;
}
}
lean_object* initialize_Init(uint8_t builtin);
lean_object* initialize_Init(uint8_t builtin);
void lean_initialize_runtime_module();
static bool _G_initialized = false;
LEAN_EXPORT lean_object* initialize_backoffs_Backoffs_Basic(uint8_t builtin) {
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
