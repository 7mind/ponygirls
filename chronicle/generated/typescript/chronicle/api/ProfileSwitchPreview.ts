import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ProfileSwitchPreview implements BaboonGeneratedLatest {
    private readonly _ownerId: string;
    private readonly _actor: string;
    private readonly _currentProfile: string;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _backfillJobs: number;

    constructor(ownerId: string, actor: string, currentProfile: string, targetProfile: string, selectionHash: string, backfillJobs: number) {
        this._ownerId = ownerId
        this._actor = actor
        this._currentProfile = currentProfile
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._backfillJobs = backfillJobs
    }

    public get ownerId(): string {
        return this._ownerId;
    }
    public get actor(): string {
        return this._actor;
    }
    public get currentProfile(): string {
        return this._currentProfile;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get backfillJobs(): number {
        return this._backfillJobs;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ownerId: this._ownerId,
            actor: this._actor,
            currentProfile: this._currentProfile,
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            backfillJobs: this._backfillJobs
        };
    }

    public with(overrides: {ownerId?: string; actor?: string; currentProfile?: string; targetProfile?: string; selectionHash?: string; backfillJobs?: number}): ProfileSwitchPreview {
        return new ProfileSwitchPreview(
            'ownerId' in overrides ? overrides.ownerId! : this._ownerId,
            'actor' in overrides ? overrides.actor! : this._actor,
            'currentProfile' in overrides ? overrides.currentProfile! : this._currentProfile,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'backfillJobs' in overrides ? overrides.backfillJobs! : this._backfillJobs
        );
    }

    public static fromPlain(obj: {ownerId: string; actor: string; currentProfile: string; targetProfile: string; selectionHash: string; backfillJobs: number}): ProfileSwitchPreview {
        return new ProfileSwitchPreview(
            obj.ownerId,
            obj.actor,
            obj.currentProfile,
            obj.targetProfile,
            obj.selectionHash,
            obj.backfillJobs
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchPreview.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchPreview.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchPreview'
    public baboonTypeIdentifier() {
        return ProfileSwitchPreview.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ProfileSwitchPreview.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ProfileSwitchPreview.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ProfileSwitchPreview.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProfileSwitchPreview_JsonCodec {
        return ProfileSwitchPreview_JsonCodec.instance
    }
    public static binCodec(): ProfileSwitchPreview_UEBACodec {
        return ProfileSwitchPreview_UEBACodec.instance
    }
}

export class ProfileSwitchPreview_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchPreview): unknown {
        if (this !== ProfileSwitchPreview_JsonCodec.lazyInstance.value) {
          return ProfileSwitchPreview_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ownerId": value.ownerId,
            "actor": value.actor,
            "currentProfile": value.currentProfile,
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "backfillJobs": value.backfillJobs,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProfileSwitchPreview {
        if (this !== ProfileSwitchPreview_JsonCodec .lazyInstance.value) {
            return ProfileSwitchPreview_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProfileSwitchPreview (
            obj["ownerId"] as string,
            obj["actor"] as string,
            obj["currentProfile"] as string,
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            BaboonJsonDecode.i32(obj["backfillJobs"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchPreview_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchPreview_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchPreview'
    public baboonTypeIdentifier() {
        return ProfileSwitchPreview_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchPreview_JsonCodec())
    public static get instance(): ProfileSwitchPreview_JsonCodec {
        return ProfileSwitchPreview_JsonCodec.lazyInstance.value
    }
}

export class ProfileSwitchPreview_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchPreview, writer: BaboonBinWriter): void {
        if (this !== ProfileSwitchPreview_UEBACodec.lazyInstance.value) {
            ProfileSwitchPreview_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.ownerId);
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
                BinTools.writeString(buffer, value.actor);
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
                BinTools.writeString(buffer, value.currentProfile);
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
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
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
            BinTools.writeString(writer, value.ownerId);
            BinTools.writeString(writer, value.actor);
            BinTools.writeString(writer, value.currentProfile);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeI32(writer, value.backfillJobs);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProfileSwitchPreview {
        if (this !== ProfileSwitchPreview_UEBACodec .lazyInstance.value) {
            return ProfileSwitchPreview_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ownerId = BinTools.readString(reader);
        const actor = BinTools.readString(reader);
        const currentProfile = BinTools.readString(reader);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const backfillJobs = BinTools.readI32(reader);
        return new ProfileSwitchPreview(
            ownerId,
            actor,
            currentProfile,
            targetProfile,
            selectionHash,
            backfillJobs,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchPreview_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchPreview_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchPreview'
    public baboonTypeIdentifier() {
        return ProfileSwitchPreview_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchPreview_UEBACodec())
    public static get instance(): ProfileSwitchPreview_UEBACodec {
        return ProfileSwitchPreview_UEBACodec.lazyInstance.value
    }
}