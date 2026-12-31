import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ProfileSwitchReceipt implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _backfillJobs: number;

    constructor(requestId: string, targetProfile: string, backfillJobs: number) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._backfillJobs = backfillJobs
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get backfillJobs(): number {
        return this._backfillJobs;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            backfillJobs: this._backfillJobs
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; backfillJobs?: number}): ProfileSwitchReceipt {
        return new ProfileSwitchReceipt(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'backfillJobs' in overrides ? overrides.backfillJobs! : this._backfillJobs
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; backfillJobs: number}): ProfileSwitchReceipt {
        return new ProfileSwitchReceipt(
            obj.requestId,
            obj.targetProfile,
            obj.backfillJobs
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchReceipt'
    public baboonTypeIdentifier() {
        return ProfileSwitchReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ProfileSwitchReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ProfileSwitchReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ProfileSwitchReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProfileSwitchReceipt_JsonCodec {
        return ProfileSwitchReceipt_JsonCodec.instance
    }
    public static binCodec(): ProfileSwitchReceipt_UEBACodec {
        return ProfileSwitchReceipt_UEBACodec.instance
    }
}

export class ProfileSwitchReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchReceipt): unknown {
        if (this !== ProfileSwitchReceipt_JsonCodec.lazyInstance.value) {
          return ProfileSwitchReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "backfillJobs": value.backfillJobs,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProfileSwitchReceipt {
        if (this !== ProfileSwitchReceipt_JsonCodec .lazyInstance.value) {
            return ProfileSwitchReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProfileSwitchReceipt (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            BaboonJsonDecode.i32(obj["backfillJobs"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchReceipt'
    public baboonTypeIdentifier() {
        return ProfileSwitchReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchReceipt_JsonCodec())
    public static get instance(): ProfileSwitchReceipt_JsonCodec {
        return ProfileSwitchReceipt_JsonCodec.lazyInstance.value
    }
}

export class ProfileSwitchReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchReceipt, writer: BaboonBinWriter): void {
        if (this !== ProfileSwitchReceipt_UEBACodec.lazyInstance.value) {
            ProfileSwitchReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetProfile);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.backfillJobs);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeI32(writer, value.backfillJobs);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProfileSwitchReceipt {
        if (this !== ProfileSwitchReceipt_UEBACodec .lazyInstance.value) {
            return ProfileSwitchReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const targetProfile = BinTools.readString(reader);
        const backfillJobs = BinTools.readI32(reader);
        return new ProfileSwitchReceipt(
            requestId,
            targetProfile,
            backfillJobs,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchReceipt'
    public baboonTypeIdentifier() {
        return ProfileSwitchReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchReceipt_UEBACodec())
    public static get instance(): ProfileSwitchReceipt_UEBACodec {
        return ProfileSwitchReceipt_UEBACodec.lazyInstance.value
    }
}