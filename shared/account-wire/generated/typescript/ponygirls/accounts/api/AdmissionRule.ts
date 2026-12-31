import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Requirement, Requirement_JsonCodec, Requirement_UEBACodec} from './Requirement.js'
import {RuleIdentity, RuleIdentity_JsonCodec, RuleIdentity_UEBACodec} from './RuleIdentity.js'

export class AdmissionRule implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _provider: string;
    private readonly _everyone: boolean;
    private readonly _asserted: Array<Requirement>;
    private readonly _identity: RuleIdentity | undefined;
    private readonly _outcome: string;

    constructor(name: string, provider: string, everyone: boolean, asserted: Array<Requirement>, identity: RuleIdentity | undefined, outcome: string) {
        this._name = name
        this._provider = provider
        this._everyone = everyone
        this._asserted = asserted
        this._identity = identity
        this._outcome = outcome
    }

    public get name(): string {
        return this._name;
    }
    public get provider(): string {
        return this._provider;
    }
    public get everyone(): boolean {
        return this._everyone;
    }
    public get asserted(): Array<Requirement> {
        return this._asserted;
    }
    public get identity(): RuleIdentity | undefined {
        return this._identity;
    }
    public get outcome(): string {
        return this._outcome;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            provider: this._provider,
            everyone: this._everyone,
            asserted: this._asserted,
            identity: this._identity !== undefined ? this._identity : undefined,
            outcome: this._outcome
        };
    }

    public with(overrides: {name?: string; provider?: string; everyone?: boolean; asserted?: Array<Requirement>; identity?: RuleIdentity | undefined; outcome?: string}): AdmissionRule {
        return new AdmissionRule(
            'name' in overrides ? overrides.name! : this._name,
            'provider' in overrides ? overrides.provider! : this._provider,
            'everyone' in overrides ? overrides.everyone! : this._everyone,
            'asserted' in overrides ? overrides.asserted! : this._asserted,
            'identity' in overrides ? overrides.identity! : this._identity,
            'outcome' in overrides ? overrides.outcome! : this._outcome
        );
    }

    public static fromPlain(obj: {name: string; provider: string; everyone: boolean; asserted: Array<Requirement>; identity: RuleIdentity | undefined; outcome: string}): AdmissionRule {
        return new AdmissionRule(
            obj.name,
            obj.provider,
            obj.everyone,
            obj.asserted,
            obj.identity,
            obj.outcome
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AdmissionRule.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AdmissionRule.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AdmissionRule'
    public baboonTypeIdentifier() {
        return AdmissionRule.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return AdmissionRule.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return AdmissionRule.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return AdmissionRule.BaboonMinReaderVersions
    }
    public static jsonCodec(): AdmissionRule_JsonCodec {
        return AdmissionRule_JsonCodec.instance
    }
    public static binCodec(): AdmissionRule_UEBACodec {
        return AdmissionRule_UEBACodec.instance
    }
}

export class AdmissionRule_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AdmissionRule): unknown {
        if (this !== AdmissionRule_JsonCodec.lazyInstance.value) {
          return AdmissionRule_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "provider": value.provider,
            "everyone": value.everyone,
            "asserted": Array.from(value.asserted).map(item => Requirement_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "identity": value.identity === undefined ? null : RuleIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.identity),
            "outcome": value.outcome,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AdmissionRule {
        if (this !== AdmissionRule_JsonCodec .lazyInstance.value) {
            return AdmissionRule_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AdmissionRule (
            obj["name"] as string,
            obj["provider"] as string,
            obj["everyone"] as boolean,
            (obj["asserted"] as unknown[]).map(item => Requirement_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["identity"] === undefined || obj["identity"] === null ? undefined : obj["identity"] === undefined || obj["identity"] === null ? undefined : RuleIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["identity"]),
            obj["outcome"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AdmissionRule_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AdmissionRule_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AdmissionRule'
    public baboonTypeIdentifier() {
        return AdmissionRule_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AdmissionRule_JsonCodec())
    public static get instance(): AdmissionRule_JsonCodec {
        return AdmissionRule_JsonCodec.lazyInstance.value
    }
}

export class AdmissionRule_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AdmissionRule, writer: BaboonBinWriter): void {
        if (this !== AdmissionRule_UEBACodec.lazyInstance.value) {
            AdmissionRule_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.provider);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.everyone);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.asserted).length);
            for (const item of value.asserted) {
                Requirement_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.identity === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                RuleIdentity_UEBACodec.instance.encode(ctx, value.identity, buffer);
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
                BinTools.writeString(buffer, value.outcome);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.provider);
            BinTools.writeBool(writer, value.everyone);
            BinTools.writeI32(writer, Array.from(value.asserted).length);
            for (const item of value.asserted) {
                Requirement_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.identity === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                RuleIdentity_UEBACodec.instance.encode(ctx, value.identity, writer);
            }
            BinTools.writeString(writer, value.outcome);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AdmissionRule {
        if (this !== AdmissionRule_UEBACodec .lazyInstance.value) {
            return AdmissionRule_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const provider = BinTools.readString(reader);
        const everyone = BinTools.readBool(reader);
        const asserted = Array.from({ length: BinTools.readCount(reader) }, () => Requirement_UEBACodec.instance.decode(ctx, reader));
        const identity = (!BinTools.readBool(reader) ? undefined : RuleIdentity_UEBACodec.instance.decode(ctx, reader));
        const outcome = BinTools.readString(reader);
        return new AdmissionRule(
            name,
            provider,
            everyone,
            asserted,
            identity,
            outcome,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AdmissionRule_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AdmissionRule_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AdmissionRule'
    public baboonTypeIdentifier() {
        return AdmissionRule_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AdmissionRule_UEBACodec())
    public static get instance(): AdmissionRule_UEBACodec {
        return AdmissionRule_UEBACodec.lazyInstance.value
    }
}