

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../../BaboonCodecsFacade.js';
import { Account, Account_JsonCodec, Account_UEBACodec } from './Account.js';
import { AccountError, AccountError_JsonCodec, AccountError_UEBACodec } from './AccountError.js';
import { Acknowledged, Acknowledged_JsonCodec, Acknowledged_UEBACodec } from './Acknowledged.js';
import { AdmissionRule, AdmissionRule_JsonCodec, AdmissionRule_UEBACodec } from './AdmissionRule.js';
import { ChangeEmailRequest, ChangeEmailRequest_JsonCodec, ChangeEmailRequest_UEBACodec } from './ChangeEmailRequest.js';
import { ChangePasswordRequest, ChangePasswordRequest_JsonCodec, ChangePasswordRequest_UEBACodec } from './ChangePasswordRequest.js';
import { Declaration, Declaration_JsonCodec, Declaration_UEBACodec } from './Declaration.js';
import { EmptyRequest, EmptyRequest_JsonCodec, EmptyRequest_UEBACodec } from './EmptyRequest.js';
import { Enrollment, Enrollment_JsonCodec, Enrollment_UEBACodec } from './Enrollment.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { IndexingProfile, IndexingProfile_JsonCodec, IndexingProfile_UEBACodec } from './IndexingProfile.js';
import { IndexingUser, IndexingUser_JsonCodec, IndexingUser_UEBACodec } from './IndexingUser.js';
import { IndexingUsers, IndexingUsers_JsonCodec, IndexingUsers_UEBACodec } from './IndexingUsers.js';
import { InspectEnrollmentRequest, InspectEnrollmentRequest_JsonCodec, InspectEnrollmentRequest_UEBACodec } from './InspectEnrollmentRequest.js';
import { InspectedEnrollment, InspectedEnrollment_JsonCodec, InspectedEnrollment_UEBACodec } from './InspectedEnrollment.js';
import { InviteRequest, InviteRequest_JsonCodec, InviteRequest_UEBACodec } from './InviteRequest.js';
import { IssueResetRequest, IssueResetRequest_JsonCodec, IssueResetRequest_UEBACodec } from './IssueResetRequest.js';
import { IssueTokenRequest, IssueTokenRequest_JsonCodec, IssueTokenRequest_UEBACodec } from './IssueTokenRequest.js';
import { IssuedEnrollment, IssuedEnrollment_JsonCodec, IssuedEnrollment_UEBACodec } from './IssuedEnrollment.js';
import { IssuedToken, IssuedToken_JsonCodec, IssuedToken_UEBACodec } from './IssuedToken.js';
import { LoginRequest, LoginRequest_JsonCodec, LoginRequest_UEBACodec } from './LoginRequest.js';
import { ManagedIdentity, ManagedIdentity_JsonCodec, ManagedIdentity_UEBACodec } from './ManagedIdentity.js';
import { ManagedUser, ManagedUser_JsonCodec, ManagedUser_UEBACodec } from './ManagedUser.js';
import { ManagedUsers, ManagedUsers_JsonCodec, ManagedUsers_UEBACodec } from './ManagedUsers.js';
import { OpenEnrollments, OpenEnrollments_JsonCodec, OpenEnrollments_UEBACodec } from './OpenEnrollments.js';
import { OwnIdentity, OwnIdentity_JsonCodec, OwnIdentity_UEBACodec } from './OwnIdentity.js';
import { PasswordPolicy, PasswordPolicy_JsonCodec, PasswordPolicy_UEBACodec } from './PasswordPolicy.js';
import { Permissions, Permissions_JsonCodec, Permissions_UEBACodec } from './Permissions.js';
import { Policy, Policy_JsonCodec, Policy_UEBACodec } from './Policy.js';
import { Profile, Profile_JsonCodec, Profile_UEBACodec } from './Profile.js';
import { Provider, Provider_JsonCodec, Provider_UEBACodec } from './Provider.js';
import { PublicSetting, PublicSetting_JsonCodec, PublicSetting_UEBACodec } from './PublicSetting.js';
import { RecoverRequest, RecoverRequest_JsonCodec, RecoverRequest_UEBACodec } from './RecoverRequest.js';
import { RedeemEnrollmentRequest, RedeemEnrollmentRequest_JsonCodec, RedeemEnrollmentRequest_UEBACodec } from './RedeemEnrollmentRequest.js';
import { ReplaceTotpRequest, ReplaceTotpRequest_JsonCodec, ReplaceTotpRequest_UEBACodec } from './ReplaceTotpRequest.js';
import { RequireTotpRequest, RequireTotpRequest_JsonCodec, RequireTotpRequest_UEBACodec } from './RequireTotpRequest.js';
import { Requirement, Requirement_JsonCodec, Requirement_UEBACodec } from './Requirement.js';
import { RuleIdentity, RuleIdentity_JsonCodec, RuleIdentity_UEBACodec } from './RuleIdentity.js';
import { SetAdminRequest, SetAdminRequest_JsonCodec, SetAdminRequest_UEBACodec } from './SetAdminRequest.js';
import { SetEnabledRequest, SetEnabledRequest_JsonCodec, SetEnabledRequest_UEBACodec } from './SetEnabledRequest.js';
import { SetIndexingRequest, SetIndexingRequest_JsonCodec, SetIndexingRequest_UEBACodec } from './SetIndexingRequest.js';
import { SetOverrideRequest, SetOverrideRequest_JsonCodec, SetOverrideRequest_UEBACodec } from './SetOverrideRequest.js';
import { SignInMethods, SignInMethods_JsonCodec, SignInMethods_UEBACodec } from './SignInMethods.js';
import { SignInProvider, SignInProvider_JsonCodec, SignInProvider_UEBACodec } from './SignInProvider.js';
import { SignInStartRequest, SignInStartRequest_JsonCodec, SignInStartRequest_UEBACodec } from './SignInStartRequest.js';
import { SignInStarted, SignInStarted_JsonCodec, SignInStarted_UEBACodec } from './SignInStarted.js';
import { SignedIn, SignedIn_JsonCodec, SignedIn_UEBACodec } from './SignedIn.js';
import { SignupActive, SignupActive_JsonCodec, SignupActive_UEBACodec } from './SignupActive.js';
import { SignupPending, SignupPending_JsonCodec, SignupPending_UEBACodec } from './SignupPending.js';
import { SignupRequest, SignupRequest_JsonCodec, SignupRequest_UEBACodec } from './SignupRequest.js';
import { Switches, Switches_JsonCodec, Switches_UEBACodec } from './Switches.js';
import { Token, Token_JsonCodec, Token_UEBACodec } from './Token.js';
import { TotpPolicy, TotpPolicy_JsonCodec, TotpPolicy_UEBACodec } from './TotpPolicy.js';
import { TotpStatus, TotpStatus_JsonCodec, TotpStatus_UEBACodec } from './TotpStatus.js';
import { User, User_JsonCodec, User_UEBACodec } from './User.js';
import { UsernamePolicy, UsernamePolicy_JsonCodec, UsernamePolicy_UEBACodec } from './UsernamePolicy.js';

class DomainPonygirlsAccountsApiV1_0_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Account_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Account_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AccountError_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AccountError_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Acknowledged_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Acknowledged_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AdmissionRule_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AdmissionRule_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ChangeEmailRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ChangeEmailRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ChangePasswordRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ChangePasswordRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Declaration_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Declaration_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(EmptyRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => EmptyRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Enrollment_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Enrollment_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingProfile_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingProfile_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingUser_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingUser_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingUsers_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingUsers_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InspectEnrollmentRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InspectEnrollmentRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InspectedEnrollment_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InspectedEnrollment_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InviteRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InviteRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IssueResetRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IssueResetRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IssueTokenRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IssueTokenRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IssuedEnrollment_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IssuedEnrollment_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IssuedToken_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IssuedToken_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ManagedIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ManagedIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ManagedUser_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ManagedUser_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ManagedUsers_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ManagedUsers_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OpenEnrollments_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OpenEnrollments_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OwnIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OwnIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PasswordPolicy_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PasswordPolicy_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Permissions_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Permissions_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Policy_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Policy_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Profile_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Profile_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Provider_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Provider_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PublicSetting_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PublicSetting_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RecoverRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RecoverRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RedeemEnrollmentRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RedeemEnrollmentRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReplaceTotpRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReplaceTotpRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RequireTotpRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RequireTotpRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Requirement_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Requirement_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RuleIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RuleIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SetAdminRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SetAdminRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SetEnabledRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SetEnabledRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SetIndexingRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SetIndexingRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SetOverrideRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SetOverrideRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignInMethods_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignInMethods_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignInProvider_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignInProvider_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignInStartRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignInStartRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignInStarted_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignInStarted_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignedIn_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignedIn_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignupActive_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignupActive_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignupPending_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignupPending_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SignupRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SignupRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Switches_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Switches_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Token_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Token_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TotpPolicy_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TotpPolicy_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TotpStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TotpStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(User_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => User_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UsernamePolicy_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UsernamePolicy_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainPonygirlsAccountsApiV1_0_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Account_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Account_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AccountError_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AccountError_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Acknowledged_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Acknowledged_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AdmissionRule_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AdmissionRule_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ChangeEmailRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ChangeEmailRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ChangePasswordRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ChangePasswordRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Declaration_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Declaration_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(EmptyRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => EmptyRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Enrollment_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Enrollment_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingProfile_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingProfile_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingUser_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingUser_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingUsers_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingUsers_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InspectEnrollmentRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InspectEnrollmentRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InspectedEnrollment_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InspectedEnrollment_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InviteRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InviteRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IssueResetRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IssueResetRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IssueTokenRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IssueTokenRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IssuedEnrollment_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IssuedEnrollment_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IssuedToken_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IssuedToken_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ManagedIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ManagedIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ManagedUser_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ManagedUser_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ManagedUsers_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ManagedUsers_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OpenEnrollments_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OpenEnrollments_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OwnIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OwnIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PasswordPolicy_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PasswordPolicy_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Permissions_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Permissions_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Policy_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Policy_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Profile_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Profile_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Provider_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Provider_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PublicSetting_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PublicSetting_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RecoverRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RecoverRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RedeemEnrollmentRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RedeemEnrollmentRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReplaceTotpRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReplaceTotpRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RequireTotpRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RequireTotpRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Requirement_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Requirement_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RuleIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RuleIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SetAdminRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SetAdminRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SetEnabledRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SetEnabledRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SetIndexingRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SetIndexingRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SetOverrideRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SetOverrideRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignInMethods_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignInMethods_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignInProvider_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignInProvider_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignInStartRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignInStartRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignInStarted_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignInStarted_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignedIn_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignedIn_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignupActive_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignupActive_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignupPending_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignupPending_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SignupRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SignupRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Switches_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Switches_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Token_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Token_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TotpPolicy_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TotpPolicy_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TotpStatus_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TotpStatus_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(User_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => User_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UsernamePolicy_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UsernamePolicy_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainPonygirlsAccountsApiV1_0_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '1.0.0'; }
}

class DomainPonygirlsAccountsApiV1_0_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "ponygirls.accounts.api/:#Account": ['1.0.0'],
        "ponygirls.accounts.api/:#AccountError": ['1.0.0'],
        "ponygirls.accounts.api/:#Acknowledged": ['1.0.0'],
        "ponygirls.accounts.api/:#AdmissionRule": ['1.0.0'],
        "ponygirls.accounts.api/:#ChangeEmailRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#ChangePasswordRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#Declaration": ['1.0.0'],
        "ponygirls.accounts.api/:#EmptyRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#Enrollment": ['1.0.0'],
        "ponygirls.accounts.api/:#Failure": ['1.0.0'],
        "ponygirls.accounts.api/:#IndexingProfile": ['1.0.0'],
        "ponygirls.accounts.api/:#IndexingUser": ['1.0.0'],
        "ponygirls.accounts.api/:#IndexingUsers": ['1.0.0'],
        "ponygirls.accounts.api/:#InspectEnrollmentRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#InspectedEnrollment": ['1.0.0'],
        "ponygirls.accounts.api/:#InviteRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#IssueResetRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#IssueTokenRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#IssuedEnrollment": ['1.0.0'],
        "ponygirls.accounts.api/:#IssuedToken": ['1.0.0'],
        "ponygirls.accounts.api/:#LoginRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#ManagedIdentity": ['1.0.0'],
        "ponygirls.accounts.api/:#ManagedUser": ['1.0.0'],
        "ponygirls.accounts.api/:#ManagedUsers": ['1.0.0'],
        "ponygirls.accounts.api/:#OpenEnrollments": ['1.0.0'],
        "ponygirls.accounts.api/:#OwnIdentity": ['1.0.0'],
        "ponygirls.accounts.api/:#PasswordPolicy": ['1.0.0'],
        "ponygirls.accounts.api/:#Permissions": ['1.0.0'],
        "ponygirls.accounts.api/:#Policy": ['1.0.0'],
        "ponygirls.accounts.api/:#Profile": ['1.0.0'],
        "ponygirls.accounts.api/:#Provider": ['1.0.0'],
        "ponygirls.accounts.api/:#PublicSetting": ['1.0.0'],
        "ponygirls.accounts.api/:#RecoverRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#RedeemEnrollmentRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#ReplaceTotpRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#RequireTotpRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#Requirement": ['1.0.0'],
        "ponygirls.accounts.api/:#RuleIdentity": ['1.0.0'],
        "ponygirls.accounts.api/:#SetAdminRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#SetEnabledRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#SetIndexingRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#SetOverrideRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#SignInMethods": ['1.0.0'],
        "ponygirls.accounts.api/:#SignInProvider": ['1.0.0'],
        "ponygirls.accounts.api/:#SignInStartRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#SignInStarted": ['1.0.0'],
        "ponygirls.accounts.api/:#SignedIn": ['1.0.0'],
        "ponygirls.accounts.api/:#SignupActive": ['1.0.0'],
        "ponygirls.accounts.api/:#SignupPending": ['1.0.0'],
        "ponygirls.accounts.api/:#SignupRequest": ['1.0.0'],
        "ponygirls.accounts.api/:#Switches": ['1.0.0'],
        "ponygirls.accounts.api/:#Token": ['1.0.0'],
        "ponygirls.accounts.api/:#TotpPolicy": ['1.0.0'],
        "ponygirls.accounts.api/:#TotpStatus": ['1.0.0'],
        "ponygirls.accounts.api/:#User": ['1.0.0'],
        "ponygirls.accounts.api/:#UsernamePolicy": ['1.0.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "ponygirls.accounts.api/:#Account": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#AccountError": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Acknowledged": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#AdmissionRule": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ChangeEmailRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ChangePasswordRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Declaration": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#EmptyRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Enrollment": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Failure": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IndexingProfile": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IndexingUser": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IndexingUsers": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#InspectEnrollmentRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#InspectedEnrollment": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#InviteRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IssueResetRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IssueTokenRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IssuedEnrollment": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#IssuedToken": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#LoginRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ManagedIdentity": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ManagedUser": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ManagedUsers": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#OpenEnrollments": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#OwnIdentity": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#PasswordPolicy": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Permissions": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Policy": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Profile": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Provider": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#PublicSetting": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#RecoverRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#RedeemEnrollmentRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#ReplaceTotpRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#RequireTotpRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Requirement": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#RuleIdentity": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SetAdminRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SetEnabledRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SetIndexingRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SetOverrideRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignInMethods": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignInProvider": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignInStartRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignInStarted": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignedIn": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignupActive": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignupPending": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#SignupRequest": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Switches": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#Token": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#TotpPolicy": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#TotpStatus": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#User": { '1.0.0': 'identical' },
        "ponygirls.accounts.api/:#UsernamePolicy": { '1.0.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainPonygirlsAccountsApiV1_0_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainPonygirlsAccountsApiV1_0_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainPonygirlsAccountsApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('ponygirls.accounts.api', '1.0.0'),
            () => new DomainPonygirlsAccountsApiV1_0_0JsonCodecs(),
            () => new DomainPonygirlsAccountsApiV1_0_0UebaCodecs(),
            () => new DomainPonygirlsAccountsApiV1_0_0Conversions(),
            () => new DomainPonygirlsAccountsApiV1_0_0Meta(),
        );
    }
}