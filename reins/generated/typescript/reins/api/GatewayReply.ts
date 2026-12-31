import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {NetworkState, NetworkState_JsonCodec, NetworkState_UEBACodec} from './NetworkState.js'

export type GatewayReply = GatewayReply_Status | GatewayReply_Invalid | GatewayReply_Conflict | GatewayReply_Unavailable

export const GatewayReply = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#GatewayReply',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#GatewayReply',
    jsonCodec(): GatewayReply_JsonCodec {
        return GatewayReply_JsonCodec.instance
    },
    binCodec(): GatewayReply_UEBACodec {
        return GatewayReply_UEBACodec.instance
    }
} as const

export class GatewayReply_Status implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#GatewayReply]#Status' as const;
    private readonly _state: NetworkState;
    private readonly _url: string;
    private readonly _reason: string | undefined;
    private readonly _detail: string | undefined;

    constructor(state: NetworkState, url: string, reason: string | undefined, detail: string | undefined) {
        this._state = state
        this._url = url
        this._reason = reason
        this._detail = detail
    }

    public get state(): NetworkState {
        return this._state;
    }
    public get url(): string {
        return this._url;
    }
    public get reason(): string | undefined {
        return this._reason;
    }
    public get detail(): string | undefined {
        return this._detail;
    }

    public toJSON(): Record<string, unknown> {
        return {
            state: this._state,
            url: this._url,
            reason: this._reason !== undefined ? this._reason : undefined,
            detail: this._detail !== undefined ? this._detail : undefined
        };
    }

    public with(overrides: {state?: NetworkState; url?: string; reason?: string | undefined; detail?: string | undefined}): GatewayReply_Status {
        return new GatewayReply_Status(
            'state' in overrides ? overrides.state! : this._state,
            'url' in overrides ? overrides.url! : this._url,
            'reason' in overrides ? overrides.reason! : this._reason,
            'detail' in overrides ? overrides.detail! : this._detail
        );
    }

    public static fromPlain(obj: {state: NetworkState; url: string; reason: string | undefined; detail: string | undefined}): GatewayReply_Status {
        return new GatewayReply_Status(
            obj.state,
            obj.url,
            obj.reason,
            obj.detail
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Status.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Status.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Status'
    public baboonTypeIdentifier() {
        return GatewayReply_Status.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GatewayReply_Status.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GatewayReply_Status.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GatewayReply_Status.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Status.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): GatewayReply_Status_JsonCodec {
        return GatewayReply_Status_JsonCodec.instance
    }
    public static binCodec(): GatewayReply_Status_UEBACodec {
        return GatewayReply_Status_UEBACodec.instance
    }
}

export class GatewayReply_Status_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Status): unknown {
        if (this !== GatewayReply_Status_JsonCodec.lazyInstance.value) {
          return GatewayReply_Status_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "state": NetworkState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "url": value.url,
            "reason": value.reason === undefined ? null : value.reason,
            "detail": value.detail === undefined ? null : value.detail,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayReply_Status {
        if (this !== GatewayReply_Status_JsonCodec .lazyInstance.value) {
            return GatewayReply_Status_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GatewayReply_Status (
            NetworkState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["url"] as string,
            obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] as string,
            obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Status_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Status_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Status'
    public baboonTypeIdentifier() {
        return GatewayReply_Status_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Status_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Status_JsonCodec())
    public static get instance(): GatewayReply_Status_JsonCodec {
        return GatewayReply_Status_JsonCodec.lazyInstance.value
    }
}

export class GatewayReply_Status_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Status, writer: BaboonBinWriter): void {
        if (this !== GatewayReply_Status_UEBACodec.lazyInstance.value) {
            GatewayReply_Status_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                NetworkState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.url);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.reason === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.reason);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.detail === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.detail);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            NetworkState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeString(writer, value.url);
            if (value.reason === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.reason);
            }
            if (value.detail === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.detail);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayReply_Status {
        if (this !== GatewayReply_Status_UEBACodec .lazyInstance.value) {
            return GatewayReply_Status_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const state = NetworkState_UEBACodec.instance.decode(ctx, reader);
        const url = BinTools.readString(reader);
        const reason = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const detail = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new GatewayReply_Status(
            state,
            url,
            reason,
            detail,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Status_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Status_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Status'
    public baboonTypeIdentifier() {
        return GatewayReply_Status_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Status_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Status_UEBACodec())
    public static get instance(): GatewayReply_Status_UEBACodec {
        return GatewayReply_Status_UEBACodec.lazyInstance.value
    }
}

export class GatewayReply_Invalid implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#GatewayReply]#Invalid' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): GatewayReply_Invalid {
        return new GatewayReply_Invalid(
            
        );
    }

    public static fromPlain(obj: {}): GatewayReply_Invalid {
        return new GatewayReply_Invalid(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Invalid.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Invalid.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Invalid'
    public baboonTypeIdentifier() {
        return GatewayReply_Invalid.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GatewayReply_Invalid.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GatewayReply_Invalid.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GatewayReply_Invalid.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Invalid.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): GatewayReply_Invalid_JsonCodec {
        return GatewayReply_Invalid_JsonCodec.instance
    }
    public static binCodec(): GatewayReply_Invalid_UEBACodec {
        return GatewayReply_Invalid_UEBACodec.instance
    }
}

export class GatewayReply_Invalid_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Invalid): unknown {
        if (this !== GatewayReply_Invalid_JsonCodec.lazyInstance.value) {
          return GatewayReply_Invalid_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayReply_Invalid {
        if (this !== GatewayReply_Invalid_JsonCodec .lazyInstance.value) {
            return GatewayReply_Invalid_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GatewayReply_Invalid (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Invalid_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Invalid_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Invalid'
    public baboonTypeIdentifier() {
        return GatewayReply_Invalid_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Invalid_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Invalid_JsonCodec())
    public static get instance(): GatewayReply_Invalid_JsonCodec {
        return GatewayReply_Invalid_JsonCodec.lazyInstance.value
    }
}

export class GatewayReply_Invalid_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Invalid, writer: BaboonBinWriter): void {
        if (this !== GatewayReply_Invalid_UEBACodec.lazyInstance.value) {
            GatewayReply_Invalid_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayReply_Invalid {
        if (this !== GatewayReply_Invalid_UEBACodec .lazyInstance.value) {
            return GatewayReply_Invalid_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new GatewayReply_Invalid(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Invalid_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Invalid_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Invalid'
    public baboonTypeIdentifier() {
        return GatewayReply_Invalid_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Invalid_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Invalid_UEBACodec())
    public static get instance(): GatewayReply_Invalid_UEBACodec {
        return GatewayReply_Invalid_UEBACodec.lazyInstance.value
    }
}

export class GatewayReply_Conflict implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#GatewayReply]#Conflict' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): GatewayReply_Conflict {
        return new GatewayReply_Conflict(
            
        );
    }

    public static fromPlain(obj: {}): GatewayReply_Conflict {
        return new GatewayReply_Conflict(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Conflict.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Conflict.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Conflict'
    public baboonTypeIdentifier() {
        return GatewayReply_Conflict.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GatewayReply_Conflict.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GatewayReply_Conflict.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GatewayReply_Conflict.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Conflict.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): GatewayReply_Conflict_JsonCodec {
        return GatewayReply_Conflict_JsonCodec.instance
    }
    public static binCodec(): GatewayReply_Conflict_UEBACodec {
        return GatewayReply_Conflict_UEBACodec.instance
    }
}

export class GatewayReply_Conflict_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Conflict): unknown {
        if (this !== GatewayReply_Conflict_JsonCodec.lazyInstance.value) {
          return GatewayReply_Conflict_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayReply_Conflict {
        if (this !== GatewayReply_Conflict_JsonCodec .lazyInstance.value) {
            return GatewayReply_Conflict_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GatewayReply_Conflict (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Conflict_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Conflict_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Conflict'
    public baboonTypeIdentifier() {
        return GatewayReply_Conflict_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Conflict_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Conflict_JsonCodec())
    public static get instance(): GatewayReply_Conflict_JsonCodec {
        return GatewayReply_Conflict_JsonCodec.lazyInstance.value
    }
}

export class GatewayReply_Conflict_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Conflict, writer: BaboonBinWriter): void {
        if (this !== GatewayReply_Conflict_UEBACodec.lazyInstance.value) {
            GatewayReply_Conflict_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayReply_Conflict {
        if (this !== GatewayReply_Conflict_UEBACodec .lazyInstance.value) {
            return GatewayReply_Conflict_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new GatewayReply_Conflict(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Conflict_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Conflict_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Conflict'
    public baboonTypeIdentifier() {
        return GatewayReply_Conflict_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Conflict_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Conflict_UEBACodec())
    public static get instance(): GatewayReply_Conflict_UEBACodec {
        return GatewayReply_Conflict_UEBACodec.lazyInstance.value
    }
}

export class GatewayReply_Unavailable implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#GatewayReply]#Unavailable' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): GatewayReply_Unavailable {
        return new GatewayReply_Unavailable(
            
        );
    }

    public static fromPlain(obj: {}): GatewayReply_Unavailable {
        return new GatewayReply_Unavailable(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Unavailable.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Unavailable.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Unavailable'
    public baboonTypeIdentifier() {
        return GatewayReply_Unavailable.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GatewayReply_Unavailable.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GatewayReply_Unavailable.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GatewayReply_Unavailable.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Unavailable.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): GatewayReply_Unavailable_JsonCodec {
        return GatewayReply_Unavailable_JsonCodec.instance
    }
    public static binCodec(): GatewayReply_Unavailable_UEBACodec {
        return GatewayReply_Unavailable_UEBACodec.instance
    }
}

export class GatewayReply_Unavailable_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Unavailable): unknown {
        if (this !== GatewayReply_Unavailable_JsonCodec.lazyInstance.value) {
          return GatewayReply_Unavailable_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayReply_Unavailable {
        if (this !== GatewayReply_Unavailable_JsonCodec .lazyInstance.value) {
            return GatewayReply_Unavailable_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GatewayReply_Unavailable (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Unavailable_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Unavailable_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Unavailable'
    public baboonTypeIdentifier() {
        return GatewayReply_Unavailable_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Unavailable_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Unavailable_JsonCodec())
    public static get instance(): GatewayReply_Unavailable_JsonCodec {
        return GatewayReply_Unavailable_JsonCodec.lazyInstance.value
    }
}

export class GatewayReply_Unavailable_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply_Unavailable, writer: BaboonBinWriter): void {
        if (this !== GatewayReply_Unavailable_UEBACodec.lazyInstance.value) {
            GatewayReply_Unavailable_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayReply_Unavailable {
        if (this !== GatewayReply_Unavailable_UEBACodec .lazyInstance.value) {
            return GatewayReply_Unavailable_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new GatewayReply_Unavailable(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_Unavailable_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_Unavailable_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#GatewayReply]#Unavailable'
    public baboonTypeIdentifier() {
        return GatewayReply_Unavailable_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_Unavailable_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_Unavailable_UEBACodec())
    public static get instance(): GatewayReply_Unavailable_UEBACodec {
        return GatewayReply_Unavailable_UEBACodec.lazyInstance.value
    }
}


export class GatewayReply_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply): unknown {
        if (this !== GatewayReply_JsonCodec.lazyInstance.value) {
          return GatewayReply_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof GatewayReply_Status) {
                return { "Status": GatewayReply_Status_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof GatewayReply_Invalid) {
                return { "Invalid": GatewayReply_Invalid_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof GatewayReply_Conflict) {
                return { "Conflict": GatewayReply_Conflict_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof GatewayReply_Unavailable) {
                return { "Unavailable": GatewayReply_Unavailable_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayReply {
        if (this !== GatewayReply_JsonCodec .lazyInstance.value) {
            return GatewayReply_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Status": return GatewayReply_Status_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Invalid": return GatewayReply_Invalid_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Conflict": return GatewayReply_Conflict_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Unavailable": return GatewayReply_Unavailable_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonTypeIdentifier() {
        return GatewayReply_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_JsonCodec())
    public static get instance(): GatewayReply_JsonCodec {
        return GatewayReply_JsonCodec.lazyInstance.value
    }
}

export class GatewayReply_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayReply, writer: BaboonBinWriter): void {
        if (this !== GatewayReply_UEBACodec.lazyInstance.value) {
            GatewayReply_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof GatewayReply_Status) {
                BinTools.writeByte(writer, 0);
                GatewayReply_Status_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof GatewayReply_Invalid) {
                BinTools.writeByte(writer, 1);
                GatewayReply_Invalid_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof GatewayReply_Conflict) {
                BinTools.writeByte(writer, 2);
                GatewayReply_Conflict_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof GatewayReply_Unavailable) {
                BinTools.writeByte(writer, 3);
                GatewayReply_Unavailable_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayReply {
        if (this !== GatewayReply_UEBACodec .lazyInstance.value) {
            return GatewayReply_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return GatewayReply_Status_UEBACodec.instance.decode(ctx, reader)
                case 1: return GatewayReply_Invalid_UEBACodec.instance.decode(ctx, reader)
                case 2: return GatewayReply_Conflict_UEBACodec.instance.decode(ctx, reader)
                case 3: return GatewayReply_Unavailable_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayReply_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayReply_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonTypeIdentifier() {
        return GatewayReply_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#GatewayReply'
    public baboonAdtTypeIdentifier() {
        return GatewayReply_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayReply_UEBACodec())
    public static get instance(): GatewayReply_UEBACodec {
        return GatewayReply_UEBACodec.lazyInstance.value
    }
}