// Samsung A53 Android 16 A536BXXSPGZK2 only. Linked into the original RX padding.
// x18 is the Android shadow call stack; preserve on all paths.
// Private HD aliases (not PSMs transmitted on the air).
.equ ALIAS_CTL, 0xf011
.equ ALIAS_INT, 0xf013
.equ ALIAS_BASE, 0xf000

.text
.p2align 2
.global store_wire_psm
store_wire_psm:
    // Replaces strh w19,[x21,#4] in L2CA_Register. RCB+2 retains local PSM.
    mov w8, w19
    mov w9, #ALIAS_CTL
    cmp w8, w9
    b.eq 1f
    mov w9, #ALIAS_INT
    cmp w8, w9
    b.ne 2f
1:  and w8, w8, #0xff
2:  strh w8, [x21,#4]
    b register_resume

.global route_incoming
route_incoming:
    // Called instead of find_rcb(PSM) only by the classic incoming connection parser.
    // x19 is the tL2C_LCB*. +0x38 is its RawAddress, +0x189 is transport.
    // Reject actual incoming requests for our internal aliases.
    mov w8, #ALIAS_CTL
    cmp w0, w8
    b.eq reject
    mov w8, #ALIAS_INT
    cmp w0, w8
    b.eq reject
    cmp w0, #0x11
    b.eq 1f
    cmp w0, #0x13
    b.ne incoming_lookup
1:
    .if DYNAMIC_RECEIVER
    // The existing HIDD peer RawAddress is the same address passed to
    // L2CA_ConnectReqWithSecurity by hidd_conn_initiate (0x9201c0/0x9201d4).
    // Do not infer the role from an arbitrary incoming peer or HID class.
    adrp x10, hd_peer
    add x10,x10,:lo12:hd_peer
    ldr w8,[x10]
    ldr w9,[x19,#0x38]
    cmp w8,w9
    b.ne incoming_lookup
    ldrh w11,[x10,#4]
    ldrh w9,[x19,#0x3c]
    cmp w11,w9
    b.ne incoming_lookup
    orr w8,w8,w11
    cmp w8,#0
    b.eq incoming_lookup
    adrp x8, hd_reg_flag
    ldrb w8,[x8,:lo12:hd_reg_flag]
    tbz w8,#0,incoming_lookup
    orr w0,w0,#ALIAS_BASE
    .elseif HAS_RECEIVER
    // Keep the original route for every other remote, including DS4.
    ldr w8,[x19,#0x38]
    mov w9,#MAC_LO
    movk w9,#MAC_MID,lsl #16
    cmp w8,w9
    b.ne incoming_lookup
    ldrh w8,[x19,#0x3c]
    mov w9,#MAC_HI
    cmp w8,w9
    b.ne incoming_lookup
    // HIDD flag (set only after both registrations have succeeded).
    adrp x8, hd_reg_flag
    ldrb w8,[x8,:lo12:hd_reg_flag]
    tbz w8,#0,incoming_lookup
    orr w0,w0,#ALIAS_BASE
    .endif
incoming_lookup:
    b lookup_rcb

reject:
    mov x0,xzr
    ret

.global guard_outgoing
guard_outgoing:
    // At L2CA_ConnectReqWithSecurity: only our selected host can receive
    // an outgoing HD connection, so the HD app cannot steal the DS4's link.
    mov w8,#ALIAS_CTL
    cmp w0,w8
    b.eq 1f
    mov w8,#ALIAS_INT
    cmp w0,w8
    b.ne 2f
1:
    .if DYNAMIC_RECEIVER
    // Outbound HD calls must match the peer selected by the native HIDD
    // state machine. A zero/unset peer must not authorize HD traffic.
    adrp x10, hd_peer
    add x10,x10,:lo12:hd_peer
    ldr w8,[x10]
    ldr w9,[x1]
    cmp w8,w9
    b.ne reject
    ldrh w11,[x10,#4]
    ldrh w9,[x1,#4]
    cmp w11,w9
    b.ne reject
    orr w8,w8,w11
    cmp w8,#0
    b.eq reject
    adrp x8, hd_reg_flag
    ldrb w8,[x8,:lo12:hd_reg_flag]
    tbz w8,#0,reject
    .elseif HAS_RECEIVER
    ldr w8,[x1]
    mov w9,#MAC_LO
    movk w9,#MAC_MID,lsl #16
    cmp w8,w9
    b.ne reject
    ldrh w8,[x1,#4]
    mov w9,#MAC_HI
    cmp w8,w9
    b.ne reject
    .else
    b reject
    .endif
2:  str x30,[x18],#8
    b connect_resume

.global real_security_registration
real_security_registration:
    // BTM_SetSecurityLevel: use the real HID PSM, preserving the original
    // authentication/encryption bits, directions, and all other arguments.
    mov w8,#ALIAS_CTL
    cmp w4,w8
    b.eq 1f
    mov w8,#ALIAS_INT
    cmp w4,w8
    b.ne 2f
1:  and w4,w4,#0xff
2:  mov w8,w0
    b sec_reg_resume

.global real_security_access
real_security_access:
    // btm_sec_l2cap_access_req: same real PSM for lookup and security policy.
    // No early success, no flags changed, no auth/cipher bypass.
    mov w8,#ALIAS_CTL
    cmp w1,w8
    b.eq 1f
    mov w8,#ALIAS_INT
    cmp w1,w8
    b.ne 2f
1:  and w1,w1,#0xff
2:  str x30,[x18],#8
    b sec_access_resume
