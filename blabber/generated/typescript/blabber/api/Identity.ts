import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Limits, Limits_JsonCodec} from './Limits.js'
import {VersionInfo, VersionInfo_JsonCodec} from './VersionInfo.js'

export class Identity implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _userType: string;
    private readonly _displayName: string;
    private readonly _tokenId: string;
    private readonly _browser: boolean;
    private readonly _actor: string;
    private readonly _admin: boolean;
    private readonly _versions: VersionInfo;
    private readonly _limits: Limits;

    constructor(userId: string, userType: string, displayName: string, tokenId: string, browser: boolean, actor: string, admin: boolean, versions: VersionInfo, limits: Limits) {
        this._userId = userId
        this._userType = userType
        this._displayName = displayName
        this._tokenId = tokenId
        this._browser = browser
        this._actor = actor
        this._admin = admin
        this._versions = versions
        this._limits = limits
    }

    public get userId(): string {
        return this._userId;
    }
    public get userType(): string {
        return this._userType;
    }
    public get displayName(): string {
        return this._displayName;
    }
    public get tokenId(): string {
        return this._tokenId;
    }
    public get browser(): boolean {
        return this._browser;
    }
    public get actor(): string {
        return this._actor;
    }
    public get admin(): boolean {
        return this._admin;
    }
    public get versions(): VersionInfo {
        return this._versions;
    }
    public get limits(): Limits {
        return this._limits;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            userType: this._userType,
            displayName: this._displayName,
            tokenId: this._tokenId,
            browser: this._browser,
            actor: this._actor,
            admin: this._admin,
            versions: this._versions,
            limits: this._limits
        };
    }

    public with(overrides: {userId?: string; userType?: string; displayName?: string; tokenId?: string; browser?: boolean; actor?: string; admin?: boolean; versions?: VersionInfo; limits?: Limits}): Identity {
        return new Identity(
            'userId' in overrides ? overrides.userId! : this._userId,
            'userType' in overrides ? overrides.userType! : this._userType,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'tokenId' in overrides ? overrides.tokenId! : this._tokenId,
            'browser' in overrides ? overrides.browser! : this._browser,
            'actor' in overrides ? overrides.actor! : this._actor,
            'admin' in overrides ? overrides.admin! : this._admin,
            'versions' in overrides ? overrides.versions! : this._versions,
            'limits' in overrides ? overrides.limits! : this._limits
        );
    }

    public static fromPlain(obj: {userId: string; userType: string; displayName: string; tokenId: string; browser: boolean; actor: string; admin: boolean; versions: VersionInfo; limits: Limits}): Identity {
        return new Identity(
            obj.userId,
            obj.userType,
            obj.displayName,
            obj.tokenId,
            obj.browser,
            obj.actor,
            obj.admin,
            obj.versions,
            obj.limits
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Identity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Identity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return Identity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return Identity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return Identity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
    }
}

export class Identity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity): unknown {
        if (this !== Identity_JsonCodec.lazyInstance.value) {
          return Identity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "userType": value.userType,
            "displayName": value.displayName,
            "tokenId": value.tokenId,
            "browser": value.browser,
            "actor": value.actor,
            "admin": value.admin,
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
            "limits": Limits_JsonCodec.instance.encode(BaboonCodecContext.Default, value.limits),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity {
        if (this !== Identity_JsonCodec .lazyInstance.value) {
            return Identity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity (
            obj["userId"] as string,
            obj["userType"] as string,
            obj["displayName"] as string,
            obj["tokenId"] as string,
            obj["browser"] as boolean,
            obj["actor"] as string,
            obj["admin"] as boolean,
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
            Limits_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["limits"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Identity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Identity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_JsonCodec())
    public static get instance(): Identity_JsonCodec {
        return Identity_JsonCodec.lazyInstance.value
    }
}