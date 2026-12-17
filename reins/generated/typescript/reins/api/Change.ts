import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export type Change = Change_Answer | Change_Done | Change_Dismiss | Change_FollowUp | Change_Viewed

export const Change = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#Change',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#Change',
    jsonCodec(): Change_JsonCodec {
        return Change_JsonCodec.instance
    }
} as const

export class Change_Answer implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Change]#Answer' as const;
    private readonly _text: string;

    constructor(text: string) {
        this._text = text
    }

    public get text(): string {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text
        };
    }

    public with(overrides: {text?: string}): Change_Answer {
        return new Change_Answer(
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {text: string}): Change_Answer {
        return new Change_Answer(
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Answer.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Answer.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Answer'
    public baboonTypeIdentifier() {
        return Change_Answer.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Change_Answer.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Change_Answer.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Change_Answer.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Answer.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Change_Answer_JsonCodec {
        return Change_Answer_JsonCodec.instance
    }
}

export class Change_Answer_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change_Answer): unknown {
        if (this !== Change_Answer_JsonCodec.lazyInstance.value) {
          return Change_Answer_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change_Answer {
        if (this !== Change_Answer_JsonCodec .lazyInstance.value) {
            return Change_Answer_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Change_Answer (
            obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Answer_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Answer_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Answer'
    public baboonTypeIdentifier() {
        return Change_Answer_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Answer_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_Answer_JsonCodec())
    public static get instance(): Change_Answer_JsonCodec {
        return Change_Answer_JsonCodec.lazyInstance.value
    }
}

export class Change_Done implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Change]#Done' as const;
    private readonly _note: string | undefined;

    constructor(note: string | undefined) {
        this._note = note
    }

    public get note(): string | undefined {
        return this._note;
    }

    public toJSON(): Record<string, unknown> {
        return {
            note: this._note !== undefined ? this._note : undefined
        };
    }

    public with(overrides: {note?: string | undefined}): Change_Done {
        return new Change_Done(
            'note' in overrides ? overrides.note! : this._note
        );
    }

    public static fromPlain(obj: {note: string | undefined}): Change_Done {
        return new Change_Done(
            obj.note
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Done.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Done.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Done'
    public baboonTypeIdentifier() {
        return Change_Done.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Change_Done.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Change_Done.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Change_Done.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Done.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Change_Done_JsonCodec {
        return Change_Done_JsonCodec.instance
    }
}

export class Change_Done_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change_Done): unknown {
        if (this !== Change_Done_JsonCodec.lazyInstance.value) {
          return Change_Done_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "note": value.note === undefined ? null : value.note,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change_Done {
        if (this !== Change_Done_JsonCodec .lazyInstance.value) {
            return Change_Done_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Change_Done (
            obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Done_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Done_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Done'
    public baboonTypeIdentifier() {
        return Change_Done_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Done_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_Done_JsonCodec())
    public static get instance(): Change_Done_JsonCodec {
        return Change_Done_JsonCodec.lazyInstance.value
    }
}

export class Change_Dismiss implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Change]#Dismiss' as const;
    private readonly _note: string | undefined;

    constructor(note: string | undefined) {
        this._note = note
    }

    public get note(): string | undefined {
        return this._note;
    }

    public toJSON(): Record<string, unknown> {
        return {
            note: this._note !== undefined ? this._note : undefined
        };
    }

    public with(overrides: {note?: string | undefined}): Change_Dismiss {
        return new Change_Dismiss(
            'note' in overrides ? overrides.note! : this._note
        );
    }

    public static fromPlain(obj: {note: string | undefined}): Change_Dismiss {
        return new Change_Dismiss(
            obj.note
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Dismiss.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Dismiss.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Dismiss'
    public baboonTypeIdentifier() {
        return Change_Dismiss.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Change_Dismiss.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Change_Dismiss.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Change_Dismiss.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Dismiss.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Change_Dismiss_JsonCodec {
        return Change_Dismiss_JsonCodec.instance
    }
}

export class Change_Dismiss_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change_Dismiss): unknown {
        if (this !== Change_Dismiss_JsonCodec.lazyInstance.value) {
          return Change_Dismiss_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "note": value.note === undefined ? null : value.note,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change_Dismiss {
        if (this !== Change_Dismiss_JsonCodec .lazyInstance.value) {
            return Change_Dismiss_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Change_Dismiss (
            obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Dismiss_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Dismiss_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Dismiss'
    public baboonTypeIdentifier() {
        return Change_Dismiss_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Dismiss_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_Dismiss_JsonCodec())
    public static get instance(): Change_Dismiss_JsonCodec {
        return Change_Dismiss_JsonCodec.lazyInstance.value
    }
}

export class Change_FollowUp implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Change]#FollowUp' as const;
    private readonly _text: string;

    constructor(text: string) {
        this._text = text
    }

    public get text(): string {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text
        };
    }

    public with(overrides: {text?: string}): Change_FollowUp {
        return new Change_FollowUp(
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {text: string}): Change_FollowUp {
        return new Change_FollowUp(
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_FollowUp.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_FollowUp.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#FollowUp'
    public baboonTypeIdentifier() {
        return Change_FollowUp.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Change_FollowUp.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Change_FollowUp.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Change_FollowUp.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_FollowUp.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Change_FollowUp_JsonCodec {
        return Change_FollowUp_JsonCodec.instance
    }
}

export class Change_FollowUp_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change_FollowUp): unknown {
        if (this !== Change_FollowUp_JsonCodec.lazyInstance.value) {
          return Change_FollowUp_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change_FollowUp {
        if (this !== Change_FollowUp_JsonCodec .lazyInstance.value) {
            return Change_FollowUp_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Change_FollowUp (
            obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_FollowUp_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_FollowUp_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#FollowUp'
    public baboonTypeIdentifier() {
        return Change_FollowUp_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_FollowUp_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_FollowUp_JsonCodec())
    public static get instance(): Change_FollowUp_JsonCodec {
        return Change_FollowUp_JsonCodec.lazyInstance.value
    }
}

export class Change_Viewed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Change]#Viewed' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Change_Viewed {
        return new Change_Viewed(
            
        );
    }

    public static fromPlain(obj: {}): Change_Viewed {
        return new Change_Viewed(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Viewed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Viewed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Viewed'
    public baboonTypeIdentifier() {
        return Change_Viewed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Change_Viewed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Change_Viewed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Change_Viewed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Viewed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Change_Viewed_JsonCodec {
        return Change_Viewed_JsonCodec.instance
    }
}

export class Change_Viewed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change_Viewed): unknown {
        if (this !== Change_Viewed_JsonCodec.lazyInstance.value) {
          return Change_Viewed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change_Viewed {
        if (this !== Change_Viewed_JsonCodec .lazyInstance.value) {
            return Change_Viewed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Change_Viewed (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_Viewed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_Viewed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Change]#Viewed'
    public baboonTypeIdentifier() {
        return Change_Viewed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_Viewed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_Viewed_JsonCodec())
    public static get instance(): Change_Viewed_JsonCodec {
        return Change_Viewed_JsonCodec.lazyInstance.value
    }
}


export class Change_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Change): unknown {
        if (this !== Change_JsonCodec.lazyInstance.value) {
          return Change_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Change_Answer) {
                return { "Answer": Change_Answer_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Change_Done) {
                return { "Done": Change_Done_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Change_Dismiss) {
                return { "Dismiss": Change_Dismiss_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Change_FollowUp) {
                return { "FollowUp": Change_FollowUp_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Change_Viewed) {
                return { "Viewed": Change_Viewed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Change {
        if (this !== Change_JsonCodec .lazyInstance.value) {
            return Change_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Answer": return Change_Answer_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Done": return Change_Done_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Dismiss": return Change_Dismiss_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "FollowUp": return Change_FollowUp_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Viewed": return Change_Viewed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Change_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Change_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Change'
    public baboonTypeIdentifier() {
        return Change_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Change'
    public baboonAdtTypeIdentifier() {
        return Change_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Change_JsonCodec())
    public static get instance(): Change_JsonCodec {
        return Change_JsonCodec.lazyInstance.value
    }
}